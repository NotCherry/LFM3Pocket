#pragma once

#include <algorithm>
#include <string>
#include <string_view>

namespace hanami {

constexpr int kMinContextTokens = 512;
constexpr int kMaxContextTokens = 131072;
constexpr int kContextStepTokens = 256;

inline constexpr bool is_valid_context_tokens(int context_tokens) {
    return context_tokens >= kMinContextTokens
            && context_tokens <= kMaxContextTokens
            && (context_tokens % kContextStepTokens) == 0;
}

/**
 * Safety thinking budget for AUTO reasoning mode (requested_budget < 0) and as an upper clamp
 * when remaining context room is tighter than max_tokens. Always reserves room for a visible
 * normal answer after injecting </think>\n.
 */
inline int auto_reasoning_safety_budget(int remaining_room) {
    if (remaining_room < 16) return 0;
    if (remaining_room < 64) return std::max(1, remaining_room / 2);
    const int reserve = std::min(256, std::max(96, remaining_room / 4));
    return std::max(32, remaining_room - reserve);
}

/**
 * Computes the effective thinking token budget for the current turn:
 * - requested_budget == 0 (OFF): 0 (disabled; <think></think> already prefilled)
 * - requested_budget < 0 (AUTO): safety cap reserving answer tokens if the model opens <think>
 * - requested_budget > 0 (LOW/MEDIUM/HIGH): clamped to auto_reasoning_safety_budget(remaining_room)
 *   so tight context windows still retain room for the final answer.
 */
constexpr int kAutoMaxThinkTokens = 512;

inline int effective_reasoning_budget(int requested_budget, int remaining_room) {
    if (requested_budget == 0) return 0;
    const int safe_cap = auto_reasoning_safety_budget(remaining_room);
    if (safe_cap <= 0) return 0;
    if (requested_budget < 0) return std::min(safe_cap, kAutoMaxThinkTokens);
    return std::min(requested_budget, safe_cap);
}

/**
 * Tracks <think>...</think> state across streamed token pieces and signals when a forced
 * </think>\n closure should be injected to guarantee room for a normal response.
 */
class ThinkBlockTracker {
public:
    ThinkBlockTracker(int budget_tokens, bool initially_in_think)
        : budget_(budget_tokens > 0 ? budget_tokens : 0),
          in_think_(budget_ > 0 && initially_in_think) {}

    void observe(std::string_view piece) {
        if (budget_ <= 0 || piece.empty()) return;
        tail_.append(piece.data(), piece.size());
        if (tail_.size() > 32) {
            tail_.erase(0, tail_.size() - 32);
        }
        if (!in_think_) {
            const size_t open_pos = tail_.rfind("<think>");
            if (open_pos != std::string::npos) {
                const size_t close_pos = tail_.find("</think>", open_pos + 7);
                if (close_pos == std::string::npos) {
                    in_think_ = true;
                }
                tail_.clear();
            }
        } else {
            if (tail_.find("</think>") != std::string::npos) {
                in_think_ = false;
                tail_.clear();
            } else {
                ++think_tokens_;
            }
        }
    }

    bool should_force_close() const {
        return budget_ > 0 && in_think_ && think_tokens_ >= budget_;
    }

    void mark_forced_closed() {
        in_think_ = false;
        tail_.clear();
    }

    bool in_think() const { return in_think_; }
    int think_tokens() const { return think_tokens_; }
    int budget() const { return budget_; }

private:
    int budget_;
    bool in_think_;
    int think_tokens_ = 0;
    std::string tail_;
};

} // namespace hanami
