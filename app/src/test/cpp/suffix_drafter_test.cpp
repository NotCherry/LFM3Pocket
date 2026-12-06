#include "suffix_drafter.h"

#include <cassert>
#include <cstdio>
#include <vector>

using hanami::spec::AdaptiveSuffixDrafter;

static void test_multiscale_suffix_matches_short_and_long() {
    AdaptiveSuffixDrafter d;
    // Short 4-token phrase repeated later (would completely miss old kNgramMatch=16!)
    std::vector<int32_t> prompt = {
        10, 20, 30, 40, 50, 60, 70, 80, 90, 91, 92, 93,
        100, 101, 102, 10, 20, 30
    };
    d.begin(prompt);
    std::vector<int32_t> draft;
    d.draft(40, 12, draft);
    assert(draft.size() >= 4);
    assert(draft[0] == 50);
    assert(draft[1] == 60);
    assert(draft[2] == 70);
    assert(draft[3] == 80);
    assert(d.last_tier_n() == 4);
}

static void test_online_indexing_catches_immediate_repetition() {
    AdaptiveSuffixDrafter d;
    std::vector<int32_t> prompt = { 1, 2, 3, 4, 5, 6, 7, 8, 9 };
    d.begin(prompt);
    // Simulate generating a structured pattern: [500, 501, 502, 503, 504, 505, 506, 507]
    for (int32_t t : { 500, 501, 502, 503, 504, 505, 506, 507, 999, 500, 501, 502 }) {
        d.observe_token(t);
    }
    // Immediate hit without waiting for a 32-token chunk flush!
    std::vector<int32_t> draft;
    d.draft(503, 8, draft);
    assert(draft.size() == 8);
    assert(draft[0] == 504);
    assert(draft[1] == 505);
    assert(draft[2] == 506);
    assert(draft[3] == 507);
    assert(draft[4] == 999);
}

static void test_cross_turn_session_prior_accelerates_followup() {
    AdaptiveSuffixDrafter d;
    std::vector<int32_t> prior = { 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52 };
    std::vector<int32_t> prompt = { 700, 701, 42, 43, 44, 45, 46 };
    d.begin(prompt, prior);
    std::vector<int32_t> draft;
    d.draft(47, 8, draft);
    assert(draft.size() == 5);
    assert(draft[0] == 48);
    assert(draft[4] == 52);
}

static void test_tier3_requires_multiple_hits_and_backs_off_on_rejects() {
    AdaptiveSuffixDrafter d;
    // Single occurrence of [10, 11, 12] -> tier 3 must NOT fire on 1 hit
    d.begin({ 10, 11, 12, 13, 14, 15, 99, 10, 11 });
    std::vector<int32_t> draft;
    d.draft(12, 8, draft);
    assert(draft.empty());

    // Two occurrences of [10, 11, 12] -> tier 3 fires
    d.begin({ 10, 11, 12, 13, 14, 15, 99, 10, 11, 12, 13, 14, 15, 88, 10, 11 });
    d.draft(12, 8, draft);
    assert(!draft.empty());
    assert(d.last_tier_n() == 3);

    // Reject 4 times in a row -> tier 3 must enter cooldown and skip drafting
    for (int i = 0; i < 4; ++i) {
        d.draft(12, 8, draft);
        if (!draft.empty()) d.accept(0);
    }
    d.draft(12, 8, draft);
    assert(draft.empty());
}

static void test_min_tier_n_filters_short_matches_when_stacked_with_neural() {
    AdaptiveSuffixDrafter d;
    d.begin({ 10, 20, 30, 40, 50, 60, 70, 99, 10, 20, 30 });
    std::vector<int32_t> draft;
    d.draft(40, 8, draft, /*min_tier_n=*/6);
    assert(draft.empty());
    d.draft(40, 8, draft, /*min_tier_n=*/4);
    assert(draft.size() >= 3);
    assert(draft[0] == 50 && draft[1] == 60 && draft[2] == 70);
}

static void test_boundary_sentinel_blocks_cross_turn_bleed() {
    AdaptiveSuffixDrafter d;
    // Prior ends with [10, 20, 30, 40] and prompt starts with [50, 60, 70, 80].
    // The sentinel inserted between prior and prompt must prevent matching [30, 40, 50, 60]
    // and must stop any prior continuation right at the boundary instead of bleeding into prompt.
    std::vector<int32_t> prior = { 10, 20, 30, 40, 41, 42 };
    std::vector<int32_t> prompt = { 50, 60, 70, 80, 10, 20, 30 };
    d.begin(prompt, prior);
    std::vector<int32_t> draft;
    d.draft(40, 8, draft);
    // Only [41, 42] precede the boundary sentinel — must NOT bleed into [50, 60].
    assert(draft.size() == 2);
    assert(draft[0] == 41 && draft[1] == 42);
}

static void test_compact_history_preserves_recent_matches() {
    AdaptiveSuffixDrafter d;
    d.begin({ 1, 2, 3, 4 });
    // Push > kMaxHistoryTokens tokens to force compact_history() at least once.
    for (int32_t i = 0; i < static_cast<int32_t>(AdaptiveSuffixDrafter::kMaxHistoryTokens) + 64; ++i) {
        d.observe_token(1000 + (i % 7000));
    }
    assert(d.history_size() <= AdaptiveSuffixDrafter::kMaxHistoryTokens);
    // Append a fresh 6-token phrase after compaction and verify immediate lookup still works.
    for (int32_t t : { 9001, 9002, 9003, 9004, 9005, 9006, 9007, 9008, 9999, 9001, 9002, 9003, 9004, 9005 }) {
        d.observe_token(t);
    }
    std::vector<int32_t> draft;
    d.draft(9006, 6, draft);
    assert(draft.size() >= 2);
    assert(draft[0] == 9007 && draft[1] == 9008);
}

static void test_vocab_range_filter_truncates_out_of_vocab_tokens() {
    std::vector<int32_t> draft = { 12, 42, 65536, 7 };
    AdaptiveSuffixDrafter::filter_tokens_in_vocab(draft, 65536);
    assert(draft.size() == 2);
    assert(draft[0] == 12 && draft[1] == 42);

    std::vector<int32_t> negative = { -1, 5, 6 };
    AdaptiveSuffixDrafter::filter_tokens_in_vocab(negative, 65536);
    assert(negative.empty());
}

int main() {
    test_multiscale_suffix_matches_short_and_long();
    test_online_indexing_catches_immediate_repetition();
    test_cross_turn_session_prior_accelerates_followup();
    test_tier3_requires_multiple_hits_and_backs_off_on_rejects();
    test_min_tier_n_filters_short_matches_when_stacked_with_neural();
    test_boundary_sentinel_blocks_cross_turn_bleed();
    test_compact_history_preserves_recent_matches();
    test_vocab_range_filter_truncates_out_of_vocab_tokens();
    std::printf("C++ suffix_drafter_test: multi-scale, online index, session cache, boundary, compaction, backoff, stacking & vocab-filter checks PASSED\n");
    return 0;
}
