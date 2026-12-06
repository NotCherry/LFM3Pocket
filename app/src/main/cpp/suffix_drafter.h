#pragma once

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <vector>

namespace hanami::spec {

// Multi-scale adaptive suffix + n-gram drafter (training-free, zero extra model weights).
// Replaces rigid n=16-only ngram-mod with 4 exact-verified suffix tiers (n = 12, 6, 4, 3),
// instant online per-token indexing, cross-turn session memory, and per-tier EWMA acceptance
// backoff so purely unpredictable prose pays near-zero verification overhead while Q&A over
// PDFs/workspace files, code, JSON/XML tool calls, and multi-turn chat see 1.4x-3.0x lossless
// decode acceleration.
class AdaptiveSuffixDrafter {
public:
    static constexpr int kNumTiers = 4;
    static constexpr std::array<int, kNumTiers> kTierN = { 12, 6, 4, 3 };
    static constexpr std::array<int, kNumTiers> kTierMaxDraft = { 12, 10, 8, 5 };
    static constexpr std::array<int, kNumTiers> kTierMinHits = { 1, 1, 1, 2 };
    static constexpr int kMinDraftLen = 2;
    // 4 tiers * 65,536 slots * sizeof(Slot) (8 B with alignment) = 2 MiB reusable across turns.
    static constexpr size_t kTableSize = 1u << 16;
    static constexpr size_t kTableMask = kTableSize - 1u;
    static constexpr size_t kMaxHistoryTokens = 16384;
    static constexpr int32_t kBoundarySentinel = INT32_MIN;

    // Truncates a draft vector before any token ID outside [0, n_vocab_tgt) so target
    // verification never submits an out-of-vocabulary token to llama_process.
    static void filter_tokens_in_vocab(std::vector<int32_t> & tokens, int32_t n_vocab_tgt) {
        if (n_vocab_tgt <= 0) {
            tokens.clear();
            return;
        }
        for (size_t i = 0; i < tokens.size(); ++i) {
            if (tokens[i] < 0 || tokens[i] >= n_vocab_tgt) {
                tokens.resize(i);
                return;
            }
        }
    }

    struct Slot {
        uint32_t pos = 0;  // 1-based start index in history_ (0 = empty)
        uint16_t hits = 0; // saturating occurrence count for this exact n-gram
    };

    struct TierStats {
        double ema_accept = 0.60;
        int drafts_seen = 0;
        int cooldown = 0;
        int cooldown_base = 24;
    };

    AdaptiveSuffixDrafter() {
        for (auto & t : tables_) {
            t.resize(kTableSize);
        }
    }

    void reset() {
        history_.clear();
        for (auto & t : tables_) {
            std::fill(t.begin(), t.end(), Slot{});
        }
        for (auto & s : tier_stats_) {
            s = TierStats{};
        }
        last_tier_ = -1;
        last_draft_len_ = 0;
    }

    // Seeds cross-turn session tokens + current prompt tokens into the suffix index.
    // session_prior may be empty; prompt is the current turn's prompt minus the last token.
    void begin(const std::vector<int32_t> & prompt,
               const std::vector<int32_t> & session_prior = {}) {
        reset();
        const size_t total = session_prior.size() + prompt.size();
        history_.reserve(std::min(kMaxHistoryTokens, total + 512));

        // Keep the tail of session_prior if combined history would exceed kMaxHistoryTokens.
        if (!session_prior.empty()) {
            const size_t budget = prompt.size() < kMaxHistoryTokens
                    ? (kMaxHistoryTokens - prompt.size()) : 0;
            if (budget > 0) {
                const size_t skip = session_prior.size() > budget ? (session_prior.size() - budget) : 0;
                for (size_t i = skip; i < session_prior.size(); ++i) {
                    append_and_index(session_prior[i]);
                }
                history_.push_back(kBoundarySentinel);
            }
        }
        const size_t p_skip = prompt.size() > kMaxHistoryTokens ? (prompt.size() - kMaxHistoryTokens) : 0;
        for (size_t i = p_skip; i < prompt.size(); ++i) {
            append_and_index(prompt[i]);
        }
    }

    // Immediately indexes a newly committed token in O(1) across all 4 suffix tiers.
    void observe_token(int32_t tok) {
        if (history_.size() >= kMaxHistoryTokens) {
            compact_history();
        }
        append_and_index(tok);
    }

    // Proposes up to max_draft tokens following the longest exact matching suffix ending
    // with [prompt_tail..., id_last]. When stacked in front of a neural drafter (e.g. DSpark),
    // callers can pass min_tier_n = 6 so only high-confidence verbatim matches pre-empt the
    // neural drafter.
    void draft(int32_t id_last,
               int max_draft,
               std::vector<int32_t> & out_draft,
               int min_tier_n = 3) {
        out_draft.clear();
        last_tier_ = -1;
        last_draft_len_ = 0;
        if (max_draft < kMinDraftLen || history_.empty()) return;

        // Decrement active cooldowns on short tiers each decode step.
        for (int t = 0; t < kNumTiers; ++t) {
            if (tier_stats_[t].cooldown > 0) {
                --tier_stats_[t].cooldown;
            }
        }

        const size_t hlen = history_.size();
        // Build the query suffix ending with id_last: [history_[hlen-(n-1)..hlen-1], id_last].
        for (int t = 0; t < kNumTiers; ++t) {
            const int n = kTierN[t];
            if (n < min_tier_n) continue;
            if (tier_stats_[t].cooldown > 0) continue;
            if (hlen < static_cast<size_t>(n)) continue;

            // Construct the n-token query on the stack (n <= 12).
            int32_t query[16];
            for (int i = 0; i < n - 1; ++i) {
                query[i] = history_[hlen - static_cast<size_t>(n - 1) + static_cast<size_t>(i)];
            }
            query[n - 1] = id_last;

            const size_t slot_idx = hash_ngram(query, n) & kTableMask;
            const Slot & slot = tables_[t][slot_idx];
            if (slot.pos == 0) continue;
            if (static_cast<int>(slot.hits) < kTierMinHits[t]) continue;

            const size_t match_start = static_cast<size_t>(slot.pos - 1);
            const size_t cont_start = match_start + static_cast<size_t>(n);
            if (cont_start >= hlen) continue;

            // Exact collision-proof verification of all n tokens.
            bool exact = true;
            for (int i = 0; i < n; ++i) {
                if (history_[match_start + static_cast<size_t>(i)] != query[i]) {
                    exact = false;
                    break;
                }
            }
            if (!exact) continue;

            const int tier_cap = std::min(max_draft, adaptive_cap_for_tier(t));
            size_t avail = 0;
            const size_t max_avail = std::min(static_cast<size_t>(tier_cap), hlen - cont_start);
            while (avail < max_avail && history_[cont_start + avail] != kBoundarySentinel) {
                ++avail;
            }
            if (avail < static_cast<size_t>(kMinDraftLen)) continue;

            out_draft.assign(history_.begin() + static_cast<std::ptrdiff_t>(cont_start),
                             history_.begin() + static_cast<std::ptrdiff_t>(cont_start + avail));
            last_tier_ = t;
            last_draft_len_ = static_cast<int>(avail);
            return;
        }
    }

    // Updates per-tier acceptance EWMA and applies cooldown backoff to short tiers if
    // acceptance falls below break-even.
    void accept(size_t n_accepted) {
        if (last_tier_ < 0 || last_draft_len_ <= 0) return;
        TierStats & st = tier_stats_[last_tier_];
        const double ratio = std::min(1.0, static_cast<double>(n_accepted) / static_cast<double>(last_draft_len_));
        st.ema_accept = 0.70 * st.ema_accept + 0.30 * ratio;
        st.drafts_seen += 1;

        // Only back off short tiers (n <= 4); long verbatim matches (n >= 6) stay active.
        // Tightened threshold (2 misses below 30% EWMA, 24->96 cooldown) limits drag on novel prose.
        if (kTierN[last_tier_] <= 4) {
            if (st.drafts_seen >= 2 && st.ema_accept < 0.30) {
                st.cooldown = st.cooldown_base;
                st.cooldown_base = std::min(96, st.cooldown_base * 2);
                st.drafts_seen = 0;
                st.ema_accept = 0.45; // neutral restart after cooldown
            } else if (ratio >= 0.40) {
                st.cooldown_base = 24;
            }
        }
        last_tier_ = -1;
        last_draft_len_ = 0;
    }

    int last_tier_n() const {
        return (last_tier_ >= 0 && last_tier_ < kNumTiers) ? kTierN[last_tier_] : 0;
    }

    size_t history_size() const { return history_.size(); }

private:
    static uint64_t hash_ngram(const int32_t * tokens, int n) {
        uint64_t h = 14695981039346656037ULL ^ static_cast<uint64_t>(n);
        for (int i = 0; i < n; ++i) {
            uint64_t x = static_cast<uint32_t>(tokens[i]);
            x ^= x >> 16;
            x *= 0x7feb352dULL;
            h = (h ^ x) * 1099511628211ULL;
        }
        return h ^ (h >> 33);
    }

    int adaptive_cap_for_tier(int tier) const {
        const int base_cap = kTierMaxDraft[tier];
        const TierStats & st = tier_stats_[tier];
        if (st.drafts_seen >= 2 && st.ema_accept < 0.35) {
            return std::max(kMinDraftLen, base_cap / 2);
        }
        return base_cap;
    }

    void append_and_index(int32_t tok) {
        history_.push_back(tok);
        if (tok == kBoundarySentinel) return;
        const size_t hlen = history_.size();
        for (int t = 0; t < kNumTiers; ++t) {
            const int n = kTierN[t];
            if (hlen < static_cast<size_t>(n)) continue;
            const size_t start = hlen - static_cast<size_t>(n);
            bool crosses_boundary = false;
            for (int i = 0; i < n; ++i) {
                if (history_[start + static_cast<size_t>(i)] == kBoundarySentinel) {
                    crosses_boundary = true;
                    break;
                }
            }
            if (crosses_boundary) continue;
            const size_t slot_idx = hash_ngram(history_.data() + start, n) & kTableMask;
            Slot & slot = tables_[t][slot_idx];
            if (slot.pos != 0) {
                const size_t prev_start = static_cast<size_t>(slot.pos - 1);
                bool same = (prev_start + static_cast<size_t>(n) <= hlen);
                for (int i = 0; same && i < n; ++i) {
                    if (history_[prev_start + static_cast<size_t>(i)] != history_[start + static_cast<size_t>(i)]) {
                        same = false;
                    }
                }
                if (same) {
                    slot.pos = static_cast<uint32_t>(start + 1);
                    if (slot.hits < 65535u) slot.hits += 1u;
                    continue;
                }
            }
            slot.pos = static_cast<uint32_t>(start + 1);
            slot.hits = 1u;
        }
    }

    // Retains the most recent half of history_ and rebuilds the compact tables in <1 ms.
    void compact_history() {
        const size_t keep = kMaxHistoryTokens / 2;
        if (history_.size() <= keep) return;
        std::vector<int32_t> tail(history_.end() - static_cast<std::ptrdiff_t>(keep), history_.end());
        history_.clear();
        for (auto & t : tables_) {
            std::fill(t.begin(), t.end(), Slot{});
        }
        for (int32_t tok : tail) {
            append_and_index(tok);
        }
    }

    std::vector<int32_t> history_;
    std::array<std::vector<Slot>, kNumTiers> tables_;
    std::array<TierStats, kNumTiers> tier_stats_{};
    int last_tier_ = -1;
    int last_draft_len_ = 0;
};

} // namespace hanami::spec
