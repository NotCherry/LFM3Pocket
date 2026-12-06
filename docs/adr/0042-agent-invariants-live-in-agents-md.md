# ADR 0042 — Agent invariants live in AGENTS.md

- Status: Accepted
- Date: 2026-11-30
- Related: [#358](https://github.com/NotCherry/LFM3Pocket/pull/358), [`AGENTS.md`](../../AGENTS.md), [`DESIGN.md`](../DESIGN.md), [ADR 0040](0040-full-inventory-emulator-gate-before-merge.md), [ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md)
- Amended: 2026-12-06 ([#393](https://github.com/NotCherry/LFM3Pocket/pull/393), [#395](https://github.com/NotCherry/LFM3Pocket/pull/395), [ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md) — the separate automated pull-request review is gone; the local script runs the same invariant audit as the unit job, which a documentation-only pull request skips)

## Context

Durable product and architecture choices live in ADRs and, for screen rules, in [`DESIGN.md`](../DESIGN.md). Coding agents also need one contract they read before editing: inference stays on its own worker, release builds keep JNI, Room, and WorkManager entry points, a shipped Room schema changes only by migration, UI colors come from the token palette, new instrumentation joins the single inventory, and a pull request stays small and single-concern. Those rules were scattered across ADRs, design notes, and review habit. [#358](https://github.com/NotCherry/LFM3Pocket/pull/358) states them in one root file and adds one local check that mirrors the deterministic CI an agent can run before opening a pull request.

## Decision

[`AGENTS.md`](../../AGENTS.md) is the machine-readable contract for coding agents and for contributors. The always-applied Cursor rule under `.cursor/rules/` points at that contract and matches it. Where a rule also lives in an ADR or in [`DESIGN.md`](../DESIGN.md), those records are the decision, and `AGENTS.md` states the rule agents follow. A change to such a rule updates the ADR or [`DESIGN.md`](../DESIGN.md) and `AGENTS.md` together. `AGENTS.md` may also state engineering contracts that CI and review enforce, such as pull-request size. Thresholds and the current file list stay in `AGENTS.md`. This record does not copy them.

`scripts/verify-fast.sh` is the local pre-PR check. ~~It mirrors the deterministic unit-job checks and the automated pull-request review.~~ It runs the static invariant audit that the unit job runs when that job runs ([ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md)). It does not duplicate every check in that job, and there is no separate automated pull-request review. Agents run it before opening or updating a pull request. The emulator gate in [ADR 0040](0040-full-inventory-emulator-gate-before-merge.md), and the arm64 release build, stay on CI.

## Consequences

- Review can treat a drift between `AGENTS.md` and an ADR, or between `AGENTS.md` and [`DESIGN.md`](../DESIGN.md), as a documentation bug in the same change that should have updated both.
- The Cursor rule stays a reminder. A constraint it repeats agrees with `AGENTS.md`.
- The local script gains a deterministic check when the unit job gains one. A green local run still leaves the emulator gate and the release build for CI.

## Alternatives considered

- **Leave the invariants only in ADRs.** Rejected. ADRs record why. Agents need one contract that lists the rules they must keep, aligned with those ADRs.
- **Put the contract only in the Cursor rule.** Rejected. The contract applies to every coding agent. The rule points at `AGENTS.md`.
- **Treat the local script as the merge gate.** Rejected. The pre-merge emulator inventory stays on CI ([ADR 0040](0040-full-inventory-emulator-gate-before-merge.md)).
