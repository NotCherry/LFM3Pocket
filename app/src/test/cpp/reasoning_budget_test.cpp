#include "reasoning_budget.h"

#include <cstdio>
#include <cstdlib>

namespace {

int failures = 0;

void check(bool cond, const char * msg) {
    if (!cond) {
        std::fprintf(stderr, "FAIL: %s\n", msg);
        ++failures;
    }
}

void test_context_bounds() {
    check(hanami::is_valid_context_tokens(512), "512 valid");
    check(hanami::is_valid_context_tokens(4096), "4096 valid");
    check(hanami::is_valid_context_tokens(8192), "8192 valid");
    check(hanami::is_valid_context_tokens(32768), "32768 valid");
    check(hanami::is_valid_context_tokens(65536), "65536 valid");
    check(hanami::is_valid_context_tokens(131072), "131072 (128k) valid");

    check(!hanami::is_valid_context_tokens(0), "0 invalid");
    check(!hanami::is_valid_context_tokens(256), "256 below min invalid");
    check(!hanami::is_valid_context_tokens(513), "513 non-step invalid");
    check(!hanami::is_valid_context_tokens(131328), "131328 above 128k invalid");
    check(!hanami::is_valid_context_tokens(-512), "negative invalid");
}

void test_effective_reasoning_budget() {
    // OFF (0) stays disabled.
    check(hanami::effective_reasoning_budget(0, 512) == 0, "OFF returns 0");
    check(hanami::effective_reasoning_budget(0, 2048) == 0, "OFF returns 0 at 2048");

    // AUTO (-1) applies a finite safety budget (capped at kAutoMaxThinkTokens) leaving answer room.
    const int auto512 = hanami::effective_reasoning_budget(-1, 512);
    check(auto512 == 384, "AUTO at 512 leaves 128 tokens for answer");
    const int auto1024 = hanami::effective_reasoning_budget(-1, 1024);
    check(auto1024 == 512, "AUTO at 1024 caps at 512 tokens");
    const int auto2048 = hanami::effective_reasoning_budget(-1, 2048);
    check(auto2048 == 512, "AUTO at 2048 caps at 512 tokens");
    const int auto8192 = hanami::effective_reasoning_budget(-1, 8192);
    check(auto8192 == 512, "AUTO at 8192 caps at 512 tokens");
    const int auto32 = hanami::effective_reasoning_budget(-1, 32);
    check(auto32 == 16, "AUTO at 32 leaves 16 tokens for answer");
    check(hanami::effective_reasoning_budget(-1, 12) == 0, "AUTO disabled below 16");

    // Explicit budgets respect requested value when room permits, and clamp near context limit.
    check(hanami::effective_reasoning_budget(192, 512) == 192, "LOW 192 fits in 512");
    check(hanami::effective_reasoning_budget(1536, 2048) == 1536, "HIGH 1536 fits in 2048");
    check(hanami::effective_reasoning_budget(1536, 200) == 104,
            "HIGH 1536 clamps to safe cap when remaining context room is 200");
}

void test_think_block_tracker_auto_force_close() {
    hanami::ThinkBlockTracker tracker(3, false);
    check(!tracker.in_think(), "AUTO starts outside think");
    tracker.observe("Hello");
    check(!tracker.in_think(), "Normal token stays outside think");
    check(!tracker.should_force_close(), "Normal token never force closes");

    tracker.observe("<think>");
    check(tracker.in_think(), "Model-emitted <think> enters think mode");
    check(!tracker.should_force_close(), "0 think tokens does not force close");

    tracker.observe(" step1");
    tracker.observe(" step2");
    check(!tracker.should_force_close(), "2 < 3 does not force close");

    tracker.observe(" step3");
    check(tracker.should_force_close(), "3 >= 3 triggers force close");
    tracker.mark_forced_closed();
    check(!tracker.in_think(), "mark_forced_closed exits think");
    check(!tracker.should_force_close(), "after close, should_force_close is false");

    // If a stubborn model immediately re-opens <think>, it triggers force close immediately.
    tracker.observe("<think>");
    check(tracker.in_think(), "re-opened <think> tracked");
    check(tracker.should_force_close(), "re-opened <think> immediately force-closes");
}

void test_think_block_tracker_natural_and_inline_close() {
    hanami::ThinkBlockTracker prefilled(4, true);
    check(prefilled.in_think(), "Prefilled starts in think");
    prefilled.observe("reasoning");
    prefilled.observe("</think>");
    check(!prefilled.in_think(), "Natural </think> exits think");
    check(!prefilled.should_force_close(), "Natural close never force-closes");

    // Single-chunk <think></think> does not get stuck in think mode.
    hanami::ThinkBlockTracker inline_tracker(4, false);
    inline_tracker.observe("<think></think>");
    check(!inline_tracker.in_think(), "Inline <think></think> stays outside think");
}

} // namespace

int main() {
    test_context_bounds();
    test_effective_reasoning_budget();
    test_think_block_tracker_auto_force_close();
    test_think_block_tracker_natural_and_inline_close();
    if (failures > 0) {
        std::fprintf(stderr, "reasoning_budget_test: %d failure(s)\n", failures);
        return 1;
    }
    std::printf("reasoning_budget_test: OK\n");
    return 0;
}
