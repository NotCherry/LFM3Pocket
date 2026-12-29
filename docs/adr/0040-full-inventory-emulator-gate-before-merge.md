# ADR 0040 — Full-inventory emulator gate before merge

- Status: Accepted
- Date: 2026-11-30
- Related: [#358](https://github.com/NotCherry/LFM3Pocket/pull/358), [#239](https://github.com/NotCherry/LFM3Pocket/issues/239), [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) (archived), [ADR 0030](archive/0030-retire-deep-tier-flake-triage-stress-gate.md) (archived), [ADR 0037](0037-release-on-merge-keep-five.md), [ADR 0041](0041-nightly-api-35-smoke-and-ci-blocker.md)

## Context

[ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) split emulator end-to-end coverage into two contracts in one gate script. Pull requests that were not documentation-only ran a narrow smoke tier: a native inference proof, app boot and the core chat UI, and a settings-restart persistence proof. The full `androidTest` inventory, plus history survival across restart and the history journey, ran on the nightly schedule and on a manual full-inventory dispatch. That record’s decision text also sent the full inventory on a non-documentation push to `main`, after the commit had landed.

That split was a speed choice. [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) rejected running the full inventory on every pull request, and it rejected sharding that inventory across emulator jobs. A pull request could be green while a regression outside the smoke proofs was untested, and that regression could merge. [#239](https://github.com/NotCherry/LFM3Pocket/issues/239) had already found a single serial run of the whole inventory too slow for review.

Documentation-only pull requests used to skip the workflow. A required check that never starts leaves branch protection waiting. [#358](https://github.com/NotCherry/LFM3Pocket/pull/358) puts the full inventory on the pre-merge path and makes the workflow report a result for a documentation-only pull request.

## Decision

This record supersedes the pull-request smoke gate in [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) and carries forward its live single-source inventory, `EXCLUDED_CLASSES`, and enrollment contract below.

1. **The pre-merge gate is the full inventory.** A pull request that is not documentation-only, and a GitHub merge-queue check, run the full explicit `androidTest` inventory and the scripted cross-process durability proofs before merge. Those proofs are the settings restart, history survival across restart, and the history journey. The nightly schedule runs that same full pass. A manual dispatch still chooses a tier and defaults to the full inventory. A push to `main` does not run this emulator workflow. Publishing a release on push stays a separate workflow and still does not wait on this gate ([ADR 0037](0037-release-on-merge-keep-five.md)).

2. **One build, parallel shards, one aggregate gate.** Each workflow run builds the emulator test APKs once and the parallel emulator shards reuse those builds. The shards split the inventory and run through to completion, so one failed shard still leaves the others’ results for the gate. One aggregate gate requires the whole inventory: no required class missing, failed, or skipped, and a run that recorded no tests fails. A failed durability proof fails its shard, and the aggregate gate requires every shard to succeed. There is no flake-triage stress run on this path ([ADR 0030](archive/0030-retire-deep-tier-flake-triage-stress-gate.md)). Stage 1 may re-start the emulator once (two starts total) only when attempt 1 fails before connected tests begin (pre-test infrastructure flake); real test failures still fail the job ([ADR 0023](0023-layered-test-timeouts.md)).

3. **Documentation-only pull requests still satisfy the required gate.** A pull request whose changes are only documentation or markdown skips the heavy build and the emulator inventory. A change-detection job still runs, and the Stage 1 CI gate succeeds, so branch protection receives a completed check. A merge-queue check runs the full inventory, including when the pull request diff was documentation-only, so the queue also receives a completed check.

4. **The narrow smoke contract remains, off this gate.** The smoke class list and the settings-restart proof stay in the same gate script. A manual smoke dispatch runs them. The newer-API nightly lane runs them ([ADR 0041](0041-nightly-api-35-smoke-and-ci-blocker.md)). Smoke classes stay a subset of the full inventory.

5. **Single-source inventory & `EXCLUDED_CLASSES` enrollment contract (carried forward from [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md)).** Both class contracts (`DEEP_REQUIRED_CLASSES` and `SMOKE_REQUIRED_CLASSES`) live in one gate script, `.github/scripts/assert-android-test-results.py`, which is the single source of truth; the emulator job derives its instrumentation class filter from that script so the classes executed and the classes required never drift. Add every new instrumentation class's simple name to `DEEP_REQUIRED_CLASSES` (which places it on the pull-request and merge-queue gate), and to `SMOKE_REQUIRED_CLASSES` when it belongs on the narrow smoke contract. Harness or helper types under `app/src/androidTest/` that are not JUnit test classes belong in `EXCLUDED_CLASSES`, each with a one-line justification; a type carrying `@Test` cannot be excluded. The `unit` job runs `python3 .github/scripts/assert-android-test-results.py --check-inventory`, which scans `app/src/androidTest/` and fails if any instrumented test class is missing from `DEEP_REQUIRED_CLASSES` or `EXCLUDED_CLASSES`, if a listed class has no source file, if an exclusion lacks justification, if an exclusion would drop a real `@Test` class, or if `SMOKE_REQUIRED_CLASSES` ceases to be a subset of `DEEP_REQUIRED_CLASSES`.

## Consequences

- A regression in the full inventory or in the durability proofs fails the pull request and the merge-queue check. The [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) consequence that a regression outside the smoke proofs can merge on a green pull request no longer holds.
- A push to `main` does not re-run this emulator workflow. The pre-merge runs are the pull-request check and, when the queue runs this workflow, the merge-queue check. This workflow does not require the queue. When the queue is not required, a pull request whose checks ran against an older base can merge, the release workflow publishes that commit ([ADR 0037](0037-release-on-merge-keep-five.md)), and the next emulator pass of the merged result is the nightly run ([ADR 0041](0041-nightly-api-35-smoke-and-ci-blocker.md)).
- The pre-merge path uses more emulator runners than the narrow smoke tier. The wait is the one-time build plus the slowest shard.
- A failure that shows up only on the newer-API smoke lane can still merge. That lane is [ADR 0041](0041-nightly-api-35-smoke-and-ci-blocker.md).
- Documentation-only pull requests stay on the fast path and do not prove the inventory. Their merge-queue check does run the inventory.
- Forgetting to enroll a new class fails the inventory check in the unit job.

## Alternatives considered

- **Keep the narrow smoke tier on pull requests.** Rejected. That is the blind spot this record closes.
- **Run the full inventory in one emulator job.** Rejected, for the reason in [#239](https://github.com/NotCherry/LFM3Pocket/issues/239). Parallel shards are how the full inventory fits on the pre-merge path. [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) had rejected sharding; that rejection is withdrawn.
- **Select tests from changed paths.** Rejected, as in [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md). A path filter drops proofs the change does not appear to touch, and it does not define the inventory.
- **Skip the workflow on documentation-only pull requests.** Rejected. A required check that never starts leaves branch protection waiting. The change-detection job reports success instead.
