# ADR 0030 — Retire the deep-tier flake-triage stress gate

- Status: Archived — superseded (retired one-off #194 repeat harness; remaining clause superseded by [ADR 0040](../0040-full-inventory-emulator-gate-before-merge.md))
- Date: 2026-11-29
- Related: [#345](https://github.com/NotCherry/LFM3Pocket/pull/345), [#194](https://github.com/NotCherry/LFM3Pocket/issues/194), [ADR 0012](0012-two-tier-emulator-e2e-gating.md), [ADR 0040](../0040-full-inventory-emulator-gate-before-merge.md)
- Amended: 2026-11-30 ([#358](https://github.com/NotCherry/LFM3Pocket/pull/358) pull-request smoke is no longer the pre-merge gate; see [ADR 0040](../0040-full-inventory-emulator-gate-before-merge.md))

## Context

[ADR 0012](0012-two-tier-emulator-e2e-gating.md) keeps two emulator end-to-end tiers. ~~Pull requests that are not documentation-only use a narrow smoke tier. A non-documentation push to `main`, the nightly schedule, and a manual deep dispatch use the deep tier.~~ Which events run the full inventory is [ADR 0040](../0040-full-inventory-emulator-gate-before-merge.md).

The deep tier's standing contract is an explicit inventory of instrumentation classes, plus scripted cross-process durability proofs that run after that inventory. While [#194](https://github.com/NotCherry/LFM3Pocket/issues/194) was open, a further repeat harness ran after those proofs on every deep pass. It did not add classes to either contract. A failure failed the deep job, so the harness gated that tier, and the same harness could be dispatched on its own for triage.

That harness was a one-off acceptance check for [#194](https://github.com/NotCherry/LFM3Pocket/issues/194): show that the nondeterministic notification and conversation-resume cases stayed stable across repeated runs. The issue is closed. [#345](https://github.com/NotCherry/LFM3Pocket/pull/345) removed the harness, the standalone triage dispatch, and the deep-pass step that ran it. No other flake-triage stress run remains on the deep path. [ADR 0012](0012-two-tier-emulator-e2e-gating.md) still described the retired gate.

## Decision

The deep and nightly tier does not run a flake-triage stress gate.

The #194 repeat harness was a one-off acceptance check for closed issue [#194](https://github.com/NotCherry/LFM3Pocket/issues/194). It is retired. It is not part of a deep pass, and it is not available as its own dispatch.

Deep gating is the explicit class inventory plus the scripted cross-process durability proofs from [ADR 0012](0012-two-tier-emulator-e2e-gating.md). A deep run fails when any class in that inventory is missing, failing, or skipped, when the run recorded no tests, or when a scripted durability proof fails. ~~Pull-request smoke is unchanged.~~ Superseded by [ADR 0040](../0040-full-inventory-emulator-gate-before-merge.md).

## Consequences

- A green deep or nightly run shows that the inventory and the durability proofs passed. It does not show that a repeat stress harness passed.
- Investigating a flaky end-to-end failure is a new piece of work. Restoring a repeat gate would be a new decision, not a revival of the #194 harness.
- ~~[ADR 0012](0012-two-tier-emulator-e2e-gating.md) stays the two-tier contract. Only its flake-triage stress-gate clause is superseded by this record.~~ This record supersedes the flake-triage stress gate. The pull-request smoke tier is superseded by [ADR 0040](../0040-full-inventory-emulator-gate-before-merge.md).
- New instrumentation classes are still enrolled in the inventory. The inventory check on the unit job is unchanged.

## Alternatives considered

- **Keep the repeat harness on every deep pass.** Rejected. The issue it was written for is closed, and a standing repeat after the durability proofs is a second failure mode outside the class inventory.
- **Keep the harness only as a manual triage dispatch.** Rejected. Nothing on the deep path called it after the issue closed, and an unused dispatch is not a gate.
