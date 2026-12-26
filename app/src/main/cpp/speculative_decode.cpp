#include "speculative_decode.h"
#include "repetition_guard.h"
#include "reasoning_budget.h"
#include "suffix_drafter.h"
#include "neural_drafter.h"

#include <jni.h>
#include <algorithm>
#include <chrono>
#include <memory>
#if defined(__ANDROID__)
#include <android/log.h>
#endif

namespace {
// Phone-tuned speculative decode parameters (ADR 0011 + Multi-Scale Adaptive Suffix + DSpark/DFlash).
constexpr int kNgramMaxDraft = hanami::kNgramMaxDraft;
constexpr int kNgramMinDraft = 2;

// Liquid AI LFM3 llama.cpp chat sampling defaults (docs.liquid.ai/deployment/on-device/llama-cpp/chat).
constexpr int32_t kChatTopK = 50;
constexpr int32_t kChatPenaltyLastN = 64;
constexpr float kChatRepeatPenalty = 1.1f;
constexpr float kChatTemp = 0.1f;

static_assert(sizeof(llama_token) == sizeof(int32_t),
              "llama_token must match int32_t for AdaptiveSuffixDrafter and repetition_guard");

struct SamplerDeleter {
    void operator()(llama_sampler * s) const {
        if (s) llama_sampler_free(s);
    }
};

struct BatchDeleter {
    void operator()(llama_batch_ext * b) const {
        if (b) llama_batch_ext_free(b);
    }
};

using SamplerPtr = std::unique_ptr<llama_sampler, SamplerDeleter>;
using BatchPtr = std::unique_ptr<llama_batch_ext, BatchDeleter>;

std::vector<llama_token> sample_and_accept_n(
        llama_sampler * smpl,
        llama_context * ctx,
        const llama_vocab * vocab,
        const std::vector<llama_token> & draft) {
    std::vector<llama_token> result;
    result.reserve(draft.size() + 1);
    size_t i = 0;
    try {
        for (; i < draft.size(); ++i) {
            const llama_token id = llama_sampler_sample(smpl, ctx, static_cast<int32_t>(i));
            llama_sampler_accept(smpl, id);
            result.push_back(id);
            if (draft[i] != id || (llama_vocab_is_eog(vocab, id) && i + 1 < draft.size())) {
                break;
            }
        }
        if (i == draft.size()) {
            const llama_token id = llama_sampler_sample(smpl, ctx, static_cast<int32_t>(i));
            llama_sampler_accept(smpl, id);
            result.push_back(id);
        }
    } catch (...) {
        result.clear();
    }
    return result;
}

bool deliver_piece(JNIEnv * env, jobject sink, jmethodID on_token, std::string & pending,
                   const std::u16string & piece, std::string & error) {
    if (!env || !sink || !on_token || piece.empty()) return true;
    const jchar * data = reinterpret_cast<const jchar *>(piece.data());
    const jsize len = static_cast<jsize>(piece.size());
    jstring out = env->NewString(data, len);
    if (!out) return false;
    env->CallVoidMethod(sink, on_token, out);
    env->DeleteLocalRef(out);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        error = "Java callback failed";
        return false;
    }
    (void) pending;
    return true;
}

// Same UTF-8 prefix decode as native.cpp (duplicate to avoid circular deps).
std::u16string decode_utf8_prefix(std::string & pending) {
    std::u16string decoded;
    size_t i = 0;
    while (i < pending.size()) {
        const uint8_t lead = static_cast<uint8_t>(pending[i]);
        uint32_t cp = 0;
        size_t width = 0;
        if (lead < 0x80) { cp = lead; width = 1; }
        else if (lead >= 0xC2 && lead <= 0xDF) { cp = lead & 0x1F; width = 2; }
        else if (lead >= 0xE0 && lead <= 0xEF) { cp = lead & 0x0F; width = 3; }
        else if (lead >= 0xF0 && lead <= 0xF4) { cp = lead & 0x07; width = 4; }
        else { decoded.push_back(u'\uFFFD'); ++i; continue; }

        if (i + width > pending.size()) break;
        bool valid = true;
        for (size_t j = 1; j < width; ++j) {
            uint8_t x = static_cast<uint8_t>(pending[i + j]);
            if ((x & 0xC0) != 0x80) { valid = false; break; }
            cp = (cp << 6) | (x & 0x3F);
        }
        if (!valid || (width == 3 && cp < 0x800) || (width == 4 && cp < 0x10000)
            || (cp >= 0xD800 && cp <= 0xDFFF) || cp > 0x10FFFF) {
            decoded.push_back(u'\uFFFD');
            ++i;
            continue;
        }
        i += width;
        if (cp <= 0xFFFF) {
            decoded.push_back(static_cast<char16_t>(cp));
        } else {
            cp -= 0x10000;
            decoded.push_back(static_cast<char16_t>(0xD800 + (cp >> 10)));
            decoded.push_back(static_cast<char16_t>(0xDC00 + (cp & 0x3FF)));
        }
    }
    pending.erase(0, i);
    return decoded;
}

void emit_token(const llama_vocab * vocab, llama_token id, hanami::TokenDelivery * delivery,
                std::string * piece_out = nullptr) {
    if (!delivery && !piece_out) return;
    char piece[512];
    const int n = llama_token_to_piece(vocab, id, piece, sizeof(piece), 0, true);
    if (n < 0) {
        if (delivery && delivery->error) *delivery->error = "Token decoding failed";
        return;
    }
    if (piece_out && n > 0) {
        piece_out->append(piece, static_cast<size_t>(n));
    }
    if (!delivery || !delivery->pending) return;
    delivery->pending->append(piece, static_cast<size_t>(n));
    const std::u16string chunk = decode_utf8_prefix(*delivery->pending);
    if (!chunk.empty() && delivery->env) {
        deliver_piece(delivery->env, delivery->sink, delivery->on_token, *delivery->pending, chunk,
                      *delivery->error);
    }
}
} // namespace

namespace hanami {

static void append_chat_sampling_stages(llama_sampler * smpl, const llama_vocab * vocab) {
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(kChatTopK));
    const int32_t n_vocab = vocab ? llama_vocab_n_tokens(vocab) : 0;
    if (n_vocab > 0) {
        llama_sampler_chain_add(smpl, llama_sampler_init_penalties(
                n_vocab, kChatPenaltyLastN, kChatRepeatPenalty, 0.0f, 0.0f));
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(kChatTemp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
}

llama_sampler * make_chat_sampler(const llama_vocab * vocab) {
    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (!smpl) return nullptr;
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(kChatTopK));
    const int32_t n_vocab = vocab ? llama_vocab_n_tokens(vocab) : 0;
    if (n_vocab > 0) {
        llama_sampler_chain_add(smpl, llama_sampler_init_penalties(
                n_vocab, kChatPenaltyLastN, kChatRepeatPenalty, 0.0f, 0.0f));
    }
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(kChatTemp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    return smpl;
}

llama_sampler * make_chat_sampler_with_lazy_grammar(
        const llama_vocab * vocab,
        const char * grammar_str,
        const char * grammar_root,
        const char * trigger_pattern) {
    llama_sampler * smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (!smpl) return nullptr;
    if (vocab && grammar_str && grammar_str[0] != '\0' && trigger_pattern && trigger_pattern[0] != '\0') {
        try {
            const char * patterns[1] = { trigger_pattern };
            const char * root = (grammar_root && grammar_root[0] != '\0') ? grammar_root : "root";
            llama_sampler * grammar_smpl = llama_sampler_init_grammar_lazy_patterns(
                    vocab, grammar_str, root, patterns, 1, nullptr, 0);
            if (grammar_smpl) {
                llama_sampler_chain_add(smpl, grammar_smpl);
            }
        } catch (...) {
            // Fall back cleanly to unconstrained sampling if regex/grammar setup fails.
        }
    }
    append_chat_sampling_stages(smpl, vocab);
    return smpl;
}

size_t kv_token_count(llama_context * ctx, llama_seq_id seq_id) {
    llama_memory_t mem = llama_get_memory(ctx);
    if (!mem) return 0;
    const llama_pos mx = llama_memory_seq_pos_max(mem, seq_id);
    if (mx < 0) return 0;
    // Hybrid/recurrent models (LFM2/LFM3) keep only the latest recurrent state cell, so
    // llama_memory_seq_pos_min(mem, seq_id) equals mx rather than 0. Hanami always fills
    // seq 0 contiguously from position 0, so mx + 1 is the true evaluated token count for
    // both pure-attention KV caches and hybrid/recurrent memories.
    return static_cast<size_t>(mx + 1);
}

bool drop_last_prompt_token_from_kv(llama_context * ctx, llama_seq_id seq_id, size_t prompt_token_count,
                                    std::string & error) {
    if (prompt_token_count == 0) {
        error = "Empty prompt for prompt lookup";
        return false;
    }
    llama_memory_t mem = llama_get_memory(ctx);
    if (!mem) {
        error = "No memory for prompt lookup";
        return false;
    }
    const size_t kv = kv_token_count(ctx, seq_id);
    if (kv == 0) {
        error = "Prompt was not evaluated before prompt lookup";
        return false;
    }
    if (kv > prompt_token_count) {
        if (!llama_memory_seq_rm(mem, seq_id, static_cast<llama_pos>(prompt_token_count), -1)) {
            error = "Cannot trim KV tail before prompt lookup";
            return false;
        }
    }
    const size_t kv2 = kv_token_count(ctx, seq_id);
    if (kv2 == prompt_token_count - 1) {
        return true;
    }
    if (kv2 != prompt_token_count) {
        error = "Prompt KV length does not match tokenizer output";
        return false;
    }
    const llama_pos last_pos = static_cast<llama_pos>(prompt_token_count - 1);
    if (!llama_memory_seq_rm(mem, seq_id, last_pos, -1)) {
        error = "Cannot trim last prompt token for prompt lookup (hybrid memory)";
        return false;
    }
    if (kv_token_count(ctx, seq_id) != prompt_token_count - 1) {
        error = "Prompt lookup KV trim failed";
        return false;
    }
    return true;
}

bool generate_sequential(
        llama_context * ctx,
        llama_batch_ext * batch,
        const llama_vocab * vocab,
        bool mrope,
        int start_position,
        int max_new_tokens,
        int context_tokens,
        std::atomic<bool> * cancelled,
        std::vector<llama_token> & generated,
        std::string & error) {
    SamplerPtr sampler(make_chat_sampler(vocab));
    if (!sampler) {
        error = "Failed to initialize sampler";
        return false;
    }

    auto setup_one = [&](llama_token tok, int pos) {
        llama_batch_ext_clear(batch);
        const int index = llama_batch_ext_add_token(batch, 0, tok);
        const llama_pos positions[4] = { pos, 0, 0, 0 };
        llama_batch_ext_set_pos(batch, index, positions);
        llama_batch_ext_set_output_logits(batch, index, true);
        (void) mrope;
    };

    int position = start_position;
    generated.clear();
    for (int i = 0; i < max_new_tokens && position + i < context_tokens; ++i) {
        if (cancelled && cancelled->load()) {
            error.clear();
            return false;
        }
        const llama_token next = llama_sampler_sample(sampler.get(), ctx, -1);
        if (llama_vocab_is_eog(vocab, next)) break;
        llama_sampler_accept(sampler.get(), next);
        generated.push_back(next);
        if (has_verbatim_token_loop(generated)) break;
        if (position + static_cast<int>(generated.size()) >= context_tokens) break;
        if (static_cast<int>(generated.size()) >= max_new_tokens) break;
        setup_one(next, position + static_cast<int>(generated.size()) - 1);
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            error = "Model failed while decoding response";
            return false;
        }
    }
    return error.empty();
}

bool generate_ngram_mod(
        llama_context * ctx,
        const llama_vocab * vocab,
        bool mrope,
        const std::vector<llama_token> & prompt_tokens,
        int max_new_tokens,
        int context_tokens,
        std::atomic<bool> * cancelled,
        TokenDelivery * delivery,
        std::vector<llama_token> & generated,
        std::vector<llama_token> * session_tokens,
        SpecDecodeStats * stats,
        std::string & error,
        const std::string & stop_trigger,
        bool * hit_stop_trigger,
        bool * handoff_needs_reprefill,
        const std::vector<llama_token> * session_prior,
        spec::NeuralDrafter * neural_drafter,
        spec::AdaptiveSuffixDrafter * reusable_suffix_drafter,
        bool * hit_think_trigger,
        ThinkBlockTracker * think_tracker) {
    if (hit_stop_trigger) *hit_stop_trigger = false;
    if (hit_think_trigger) *hit_think_trigger = false;
    if (handoff_needs_reprefill) *handoff_needs_reprefill = false;
    if (prompt_tokens.empty()) {
        error = "Empty prompt for speculative decode";
        return false;
    }

    const llama_model * model = llama_get_model(ctx);
    const bool is_hybrid_or_recr = model && (llama_model_is_hybrid(model) || llama_model_is_recurrent(model));
    const int max_rs_draft = is_hybrid_or_recr
            ? static_cast<int>(llama_n_rs_seq(ctx))
            : std::max(kNgramMaxDraft, neural_drafter ? neural_drafter->max_draft() : 0);
    if (is_hybrid_or_recr && max_rs_draft < kNgramMinDraft) {
        error = "Cannot trim last prompt token for prompt lookup (hybrid memory)";
        return false;
    }

    if (!drop_last_prompt_token_from_kv(ctx, 0, prompt_tokens.size(), error)) {
        return false;
    }
    if (neural_drafter) {
        neural_drafter->trim_kv(static_cast<llama_pos>(prompt_tokens.size() - 1));
        neural_drafter->reset_turn_stats();
    }
    if (stats) {
        stats->n_prompt_tail_duplicate = 0;
        if (kv_token_count(ctx, 0) + 1 != prompt_tokens.size()) {
            stats->n_prompt_tail_duplicate = 1;
            error = "Last prompt token was still present in KV before prompt lookup";
            return false;
        }
    }

    // ngram-mod verifies small batches (id_last + up to kNgramMaxDraft drafts) on every
    // decode step. Keep those verification batches on the decode thread count (e.g. big cores
    // only on 2+6 SoCs like RMX2170) so little cores do not introduce barrier stalls, then
    // restore n_threads_batch on exit so subsequent turns keep full-speed prompt prefill.
    struct ScopedDecodeBatchThreads {
        llama_context * ctx;
        int32_t saved_threads;
        int32_t saved_batch_threads;
        bool changed = false;

        explicit ScopedDecodeBatchThreads(llama_context * c)
            : ctx(c),
              saved_threads(c ? llama_n_threads(c) : 0),
              saved_batch_threads(c ? llama_n_threads_batch(c) : 0) {
            if (ctx && saved_threads > 0 && saved_batch_threads != saved_threads) {
                llama_set_n_threads(ctx, saved_threads, saved_threads);
                changed = true;
            }
        }

        ~ScopedDecodeBatchThreads() {
            if (changed && ctx) {
                llama_set_n_threads(ctx, saved_threads, saved_batch_threads);
            }
        }
    };
    ScopedDecodeBatchThreads decode_threads_guard(ctx);

    SamplerPtr smpl(make_chat_sampler(vocab));
    if (!smpl) {
        error = "Failed to initialize sampler for prompt lookup";
        return false;
    }
    BatchPtr batch_tgt(llama_batch_ext_init(ctx));
    if (!batch_tgt) {
        error = "Failed to allocate decode batch for prompt lookup";
        return false;
    }

    (void) mrope;
    const llama_seq_id seq_id = 0;
    const int max_batch_draft = std::min(
            max_rs_draft, std::max(0, static_cast<int>(llama_n_batch(ctx)) - 1));

    std::vector<llama_token> prompt_tgt;
    if (prompt_tokens.size() > 1) {
        prompt_tgt.assign(prompt_tokens.begin(), prompt_tokens.end() - 1);
    }

    llama_token id_last = prompt_tokens.back();
    int n_past = static_cast<int>(prompt_tokens.size()) - 1;

    std::unique_ptr<spec::AdaptiveSuffixDrafter> owned_suffix_drafter;
    spec::AdaptiveSuffixDrafter * suffix_ptr = reusable_suffix_drafter;
    if (!suffix_ptr) {
        owned_suffix_drafter = std::make_unique<spec::AdaptiveSuffixDrafter>();
        suffix_ptr = owned_suffix_drafter.get();
    }
    spec::AdaptiveSuffixDrafter & suffix_drafter = *suffix_ptr;
    const int32_t n_vocab_tgt = vocab ? llama_vocab_n_tokens(vocab) : 0;
    if (session_prior && !session_prior->empty()) {
        suffix_drafter.begin(prompt_tgt, *session_prior);
    } else {
        suffix_drafter.begin(prompt_tgt);
    }

    std::vector<llama_token> draft;
    std::vector<llama_token> committed_inputs;
    committed_inputs.reserve(static_cast<size_t>(std::max(kNgramMaxDraft, max_batch_draft)) + 2u);
    int dbg_rounds = 0, dbg_neural_calls = 0, dbg_neural_empty = 0;
    int dbg_neural_drafted = 0, dbg_neural_accepted = 0;
    int dbg_suffix_calls = 0, dbg_suffix_drafted = 0, dbg_suffix_accepted = 0;
    int dbg_inject_fail = 0;
    int dbg_force_closed = 0;
#if defined(__ANDROID__)
    double dbg_suffix_us = 0.0;
    double dbg_draft_us = 0.0;
    double dbg_verify_us = 0.0;
    double dbg_inject_us = 0.0;
    using SteadyClock = std::chrono::steady_clock;
    auto elapsed_us = [](SteadyClock::time_point t0) -> double {
        return std::chrono::duration<double, std::micro>(SteadyClock::now() - t0).count();
    };
#endif
    bool has_eos = false;
    const bool watch_stop = !stop_trigger.empty();
    const bool watch_think_handoff = hit_think_trigger != nullptr;
    const bool watch_think_budget = think_tracker != nullptr && think_tracker->budget() > 0;
    const bool watch_trigger = watch_stop || watch_think_handoff || watch_think_budget;
    const size_t trigger_keep = std::max<size_t>(16, stop_trigger.size());
    std::string trigger_tail;
    generated.clear();
    llama_memory_t mem = llama_get_memory(ctx);

    auto trim_kv_tail = [&](int from_pos) -> bool {
        if (neural_drafter) {
            neural_drafter->trim_kv(static_cast<llama_pos>(from_pos));
        }
        if (!mem) return false;
        const size_t cur_kv = kv_token_count(ctx, seq_id);
        if (from_pos >= 0 && static_cast<size_t>(from_pos) >= cur_kv) {
            return true;
        }
        return llama_memory_seq_rm(mem, seq_id, from_pos, -1);
    };

    auto add_token = [&](llama_token tok, int pos) {
        const int32_t idx = llama_batch_ext_add_token(batch_tgt.get(), seq_id, tok);
        const llama_pos positions[4] = { pos, 0, 0, 0 };
        llama_batch_ext_set_pos(batch_tgt.get(), idx, positions);
        llama_batch_ext_set_output_logits(batch_tgt.get(), idx, true);
    };

    auto finish_session = [&]() {
        if (!session_tokens) return;
        trim_kv_tail(n_past);
        const size_t kv = kv_token_count(ctx, seq_id);
        const size_t np = static_cast<size_t>(n_past);
        auto build_layout = [&](bool full_prompt) {
            std::vector<llama_token> layout;
            if (full_prompt) {
                layout = prompt_tokens;
            } else if (prompt_tokens.size() > 1) {
                layout.assign(prompt_tokens.begin(), prompt_tokens.end() - 1);
            } else {
                layout = prompt_tokens;
            }
            layout.insert(layout.end(), generated.begin(), generated.end());
            if (layout.size() > np) layout.resize(np);
            return layout;
        };
        for (const bool full_prompt : {true, false}) {
            std::vector<llama_token> layout = build_layout(full_prompt);
            if (layout.size() == kv && kv == np) {
                *session_tokens = std::move(layout);
                return;
            }
        }
        *session_tokens = build_layout(false);
        if (session_tokens->empty() && np == 0) return;
        if (session_tokens->size() != np) *session_tokens = build_layout(true);
    };

    while (!has_eos && error.empty() && static_cast<int>(generated.size()) < max_new_tokens) {
        if (cancelled && cancelled->load()) {
            error.clear();
            return false;
        }

        int n_draft_max = context_tokens - n_past - 2;
        n_draft_max = std::min(n_draft_max, max_new_tokens - static_cast<int>(generated.size()) - 1);
        n_draft_max = std::max(0, std::min(n_draft_max, max_batch_draft));
        const int batch_id_last_pos = n_past;

        // Hybrid stacked drafting:
        // 1. Try zero-cost multi-scale suffix lookup first (high-confidence n>=6 when neural
        //    drafter is loaded; all 4 tiers n=12/6/4/3 when standalone).
        // 2. If no suffix match, invoke loaded NeuralDrafter (DSpark / DFlash / Draft-Simple).
        bool used_suffix = false;
        bool used_neural = false;
        const bool neural_active = neural_drafter && !neural_drafter->is_backed_off();
#if defined(__ANDROID__)
        const auto t_suffix_start = SteadyClock::now();
#endif
        suffix_drafter.draft(id_last, n_draft_max, draft, neural_active ? 6 : 3);
#if defined(__ANDROID__)
        dbg_suffix_us += elapsed_us(t_suffix_start);
#endif
        if (!draft.empty()) {
            used_suffix = true;
        } else if (neural_active && n_draft_max >= 1) {
#if defined(__ANDROID__)
            const auto t_draft_start = SteadyClock::now();
#endif
            neural_drafter->draft(id_last, static_cast<llama_pos>(batch_id_last_pos), n_draft_max, draft);
#if defined(__ANDROID__)
            dbg_draft_us += elapsed_us(t_draft_start);
#endif
            used_neural = true;
        }
        // Defense-in-depth: never pass any out-of-target-vocab token to llama_process().
        spec::AdaptiveSuffixDrafter::filter_tokens_in_vocab(draft, n_vocab_tgt);

        llama_batch_ext_clear(batch_tgt.get());
        add_token(id_last, batch_id_last_pos);
        if (stats) stats->n_eval_tokens += 1;
        n_past += 1;
        for (size_t i = 0; i < draft.size(); ++i) {
            add_token(draft[i], n_past + static_cast<int>(i));
            if (stats) stats->n_eval_tokens += 1;
        }

#if defined(__ANDROID__)
        const auto t_verify_start = SteadyClock::now();
#endif
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch_tgt.get()) != 0) {
            error = "Model failed while decoding response";
            break;
        }

        const size_t n_draft = draft.size();
        std::vector<llama_token> ids = sample_and_accept_n(smpl.get(), ctx, vocab, draft);
#if defined(__ANDROID__)
        dbg_verify_us += elapsed_us(t_verify_start);
#endif
        if (ids.empty()) {
            error = "Sampling failed during speculation";
            break;
        }

        const size_t n_accepted = ids.size() - 1;
        if (stats) {
            stats->n_drafted += static_cast<int>(n_draft);
            stats->n_accept += static_cast<int>(n_accepted);
        }

        ++dbg_rounds;
        if (used_suffix) {
            ++dbg_suffix_calls;
            dbg_suffix_drafted += static_cast<int>(n_draft);
            dbg_suffix_accepted += static_cast<int>(n_accepted);
            suffix_drafter.accept(n_accepted);
        } else if (used_neural && neural_drafter) {
            ++dbg_neural_calls;
            if (n_draft == 0) ++dbg_neural_empty;
            dbg_neural_drafted += static_cast<int>(n_draft);
            dbg_neural_accepted += static_cast<int>(n_accepted);
            neural_drafter->on_draft_call(n_draft, n_accepted);
        }

        const int n_committed = static_cast<int>(ids.size());
        if (neural_drafter && n_committed > 0) {
            committed_inputs.clear();
            committed_inputs.push_back(id_last);
            for (int i = 0; i + 1 < n_committed && static_cast<size_t>(i) < draft.size(); ++i) {
                committed_inputs.push_back(draft[static_cast<size_t>(i)]);
            }
#if defined(__ANDROID__)
            const auto t_inject_start = SteadyClock::now();
#endif
            const bool injected = neural_drafter->on_target_decoded(
                    committed_inputs.data(),
                    static_cast<llama_pos>(batch_id_last_pos),
                    static_cast<int32_t>(committed_inputs.size()));
#if defined(__ANDROID__)
            dbg_inject_us += elapsed_us(t_inject_start);
#endif
            if (!injected) {
                ++dbg_inject_fail;
                // Non-fatal: reset draft KV if feature injection ever fails; suffix drafter continues.
                neural_drafter->reset_kv();
            }
        }

        int n_output = 0;
        bool forced_closed_this_round = false;
        for (int i = 0; i < n_committed; ++i) {
            const llama_token t = ids[static_cast<size_t>(i)];
            if (llama_vocab_is_eog(vocab, t)) {
                has_eos = true;
                n_past = batch_id_last_pos + i;
                trim_kv_tail(n_past);
                break;
            }
            prompt_tgt.push_back(id_last);
            suffix_drafter.observe_token(id_last);
            id_last = t;
            generated.push_back(t);
            n_output += 1;

            std::string piece_text;
            if ((delivery && delivery->env) || watch_trigger) {
                emit_token(vocab, t, (delivery && delivery->env) ? delivery : nullptr,
                           watch_trigger ? &piece_text : nullptr);
                if (delivery && delivery->error && !delivery->error->empty()) break;
            }

            if ((watch_stop || watch_think_handoff) && !piece_text.empty()) {
                trigger_tail.append(piece_text);
                const bool matched_stop = watch_stop && trigger_tail.find(stop_trigger) != std::string::npos;
                bool matched_think = false;
                if (!matched_stop && watch_think_handoff) {
                    const size_t open_pos = trigger_tail.rfind("<think>");
                    if (open_pos != std::string::npos
                            && trigger_tail.find("</think>", open_pos + 7) == std::string::npos) {
                        matched_think = true;
                    }
                }
                if (matched_stop || matched_think) {
                    const int eval_pos = batch_id_last_pos + i + 1;
                    bool handoff_ready = trim_kv_tail(eval_pos);
                    if (handoff_ready && eval_pos < context_tokens) {
                        llama_batch_ext_clear(batch_tgt.get());
                        add_token(t, eval_pos);
                        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch_tgt.get()) != 0) {
                            handoff_ready = false;
                        } else {
                            n_past = eval_pos + 1;
                        }
                    } else if (handoff_ready) {
                        n_past = eval_pos;
                    }
                    if (!handoff_ready) {
                        if (handoff_needs_reprefill) {
                            // Hybrid memory could not partial-trim at eval_pos: ask caller to
                            // clear KV and re-prefill prompt + generated before sequential continue.
                            *handoff_needs_reprefill = true;
                            if (matched_stop && hit_stop_trigger) *hit_stop_trigger = true;
                            if (matched_think && hit_think_trigger) *hit_think_trigger = true;
                        } else {
                            error = matched_stop
                                    ? "Cannot trim KV tail during tool grammar handoff"
                                    : "Cannot trim KV tail during thinking handoff";
                        }
                        has_eos = true;
                        break;
                    }
                    if (matched_stop && hit_stop_trigger) *hit_stop_trigger = true;
                    if (matched_think && hit_think_trigger) *hit_think_trigger = true;
                    has_eos = true;
                    break;
                } else if (trigger_tail.size() > trigger_keep * 2) {
                    trigger_tail.erase(0, trigger_tail.size() - trigger_keep);
                }
            }

            if (watch_think_budget && !piece_text.empty()) {
                think_tracker->observe(piece_text);
                if (think_tracker->should_force_close()) {
                    static constexpr const char kCloseThink[] = "</think>\n";
                    static constexpr int32_t kCloseThinkLen = static_cast<int32_t>(sizeof(kCloseThink) - 1);
                    const int eval_pos = batch_id_last_pos + i + 1;
                    int close_count = llama_tokenize(vocab, kCloseThink, kCloseThinkLen, nullptr, 0, false, true);
                    if (close_count < 0) close_count = -close_count;
                    if (close_count > 0
                            && eval_pos + close_count + 1 < context_tokens
                            && static_cast<int>(generated.size()) + close_count < max_new_tokens) {
                        std::vector<llama_token> close_tokens(static_cast<size_t>(close_count));
                        const int converted_close = llama_tokenize(
                                vocab, kCloseThink, kCloseThinkLen,
                                close_tokens.data(), close_count, false, true);
                        if (converted_close > 0) {
                            close_tokens.resize(static_cast<size_t>(converted_close));
                            bool inject_ok = trim_kv_tail(eval_pos);
                            if (inject_ok) {
                                llama_batch_ext_clear(batch_tgt.get());
                                for (size_t j = 0; j < close_tokens.size(); ++j) {
                                    const llama_token etok = (j == 0) ? t : close_tokens[j - 1];
                                    const int32_t idx = llama_batch_ext_add_token(batch_tgt.get(), seq_id, etok);
                                    const llama_pos positions[4] = { eval_pos + static_cast<int>(j), 0, 0, 0 };
                                    llama_batch_ext_set_pos(batch_tgt.get(), idx, positions);
                                    llama_batch_ext_set_output_logits(
                                            batch_tgt.get(), idx, j + 1 == close_tokens.size());
                                }
                                if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch_tgt.get()) != 0) {
                                    inject_ok = false;
                                }
                            }
                            if (!inject_ok) {
                                if (delivery && delivery->env && delivery->pending) {
                                    delivery->pending->append(kCloseThink, static_cast<size_t>(kCloseThinkLen));
                                    const std::u16string chunk = decode_utf8_prefix(*delivery->pending);
                                    if (!chunk.empty()) {
                                        deliver_piece(delivery->env, delivery->sink, delivery->on_token,
                                                      *delivery->pending, chunk, *delivery->error);
                                    }
                                }
                                generated.insert(generated.end(), close_tokens.begin(), close_tokens.end());
                                think_tracker->mark_forced_closed();
                                ++dbg_force_closed;
                                if (handoff_needs_reprefill) {
                                    *handoff_needs_reprefill = true;
                                } else {
                                    error = "Cannot trim KV tail during thinking force-close";
                                }
                                has_eos = true;
                                break;
                            }
                            try {
                                for (llama_token ct : close_tokens) {
                                    llama_sampler_accept(smpl.get(), ct);
                                }
                            } catch (...) {}
                            if (neural_drafter) {
                                std::vector<llama_token> inject_toks;
                                inject_toks.reserve(close_tokens.size());
                                inject_toks.push_back(t);
                                for (size_t j = 0; j + 1 < close_tokens.size(); ++j) {
                                    inject_toks.push_back(close_tokens[j]);
                                }
#if defined(__ANDROID__)
                                const auto t_inject_start = SteadyClock::now();
#endif
                                const bool d_ok = neural_drafter->on_target_decoded(
                                        inject_toks.data(),
                                        static_cast<llama_pos>(eval_pos),
                                        static_cast<int32_t>(inject_toks.size()));
#if defined(__ANDROID__)
                                dbg_inject_us += elapsed_us(t_inject_start);
#endif
                                if (!d_ok) {
                                    ++dbg_inject_fail;
                                    neural_drafter->reset_kv();
                                }
                            }
                            if (delivery && delivery->env && delivery->pending) {
                                delivery->pending->append(kCloseThink, static_cast<size_t>(kCloseThinkLen));
                                const std::u16string chunk = decode_utf8_prefix(*delivery->pending);
                                if (!chunk.empty()) {
                                    deliver_piece(delivery->env, delivery->sink, delivery->on_token,
                                                  *delivery->pending, chunk, *delivery->error);
                                }
                                if (delivery->error && !delivery->error->empty()) {
                                    has_eos = true;
                                    break;
                                }
                            }
                            for (llama_token ct : close_tokens) {
                                prompt_tgt.push_back(id_last);
                                suffix_drafter.observe_token(id_last);
                                id_last = ct;
                                generated.push_back(ct);
                                n_output += 1;
                            }
                            n_past = eval_pos + static_cast<int>(close_tokens.size());
                            if (stats) stats->n_eval_tokens += static_cast<int>(close_tokens.size());
                            think_tracker->mark_forced_closed();
                            ++dbg_force_closed;
                            forced_closed_this_round = true;
                            break;
                        }
                    }
                    think_tracker->mark_forced_closed();
                }
            }

            if (static_cast<int>(generated.size()) >= max_new_tokens
                    || has_verbatim_token_loop(generated)) {
                has_eos = true;
                n_past = batch_id_last_pos + i + 1;
                trim_kv_tail(n_past);
                break;
            }
        }

        if (!has_eos && error.empty() && !forced_closed_this_round) {
            n_past = batch_id_last_pos + n_committed;
            if (!trim_kv_tail(n_past)) {
                error = "Cannot trim KV tail during prompt lookup (hybrid memory)";
                break;
            }
        }

        draft.clear();

        if (stats) stats->n_predict += n_output;
    }

    if (stats) stats->n_predict = static_cast<int>(generated.size());

#if defined(__ANDROID__)
    __android_log_print(ANDROID_LOG_DEBUG, "HanamiSpec",
            "done gen=%zu rounds=%d neural(calls=%d empty=%d acc=%d/%d backed_off=%d inj_fail=%d) "
            "suffix(calls=%d acc=%d/%d) force_close=%d "
            "time_ms(suffix=%.1f draft=%.1f verify=%.1f inject=%.1f)",
            generated.size(), dbg_rounds, dbg_neural_calls, dbg_neural_empty,
            dbg_neural_accepted, dbg_neural_drafted,
            (neural_drafter && neural_drafter->is_backed_off()) ? 1 : 0,
            dbg_inject_fail, dbg_suffix_calls, dbg_suffix_accepted, dbg_suffix_drafted,
            dbg_force_closed,
            dbg_suffix_us / 1000.0, dbg_draft_us / 1000.0,
            dbg_verify_us / 1000.0, dbg_inject_us / 1000.0);
#endif

    finish_session();

    return error.empty();
}

} // namespace hanami