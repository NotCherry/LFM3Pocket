# ADR 0057 — Deterministic invariant audit, no AI pull-request review

- Status: Accepted
- Date: 2026-12-06
- Related: [#393](https://github.com/NotCherry/LFM3Pocket/pull/393), [ADR 0042](0042-agent-invariants-live-in-agents-md.md), [ADR 0043](0043-release-parity-static-gates.md), [ADR 0040](0040-full-inventory-emulator-gate-before-merge.md), [`AGENTS.md`](../../AGENTS.md)

## Context

Pull requests used to run a separate automated review on every change aimed at the default branch. That workflow could write on the pull request, held an optional third-party model API key, and posted a standing review comment. Its model step was allowed to fail without failing the job. The same workflow also ran a deterministic audit of repository invariants, so a machine-checkable failure shared a check with a non-deterministic model call and a comment.

[#393](https://github.com/NotCherry/LFM3Pocket/pull/393) removed that workflow. The deterministic audit stayed, as a blocking step of Android Stage 1 CI. The required status checks on the default branch kept the Stage 1 CI gate and dropped the automated review check. The contributor contract and the local fast pre-PR script now treat that audit as part of Stage 1, not as a separate review.

Merge already depends on other deterministic gates: the full instrumentation inventory on the emulator ([ADR 0040](0040-full-inventory-emulator-gate-before-merge.md)) and the release-parity static checks ([ADR 0043](0043-release-parity-static-gates.md)). Agent-facing rules for those gates live in [`AGENTS.md`](../../AGENTS.md) ([ADR 0042](0042-agent-invariants-live-in-agents-md.md)).

## Decision

Pull-request merge gating is deterministic only.

No AI or other language-model reviewer runs in CI. Pull-request workflows do not use a third-party model API key, and they do not take permission to write on the pull request in order to publish a review. CI does not post automated review comments.

The static invariant audit is a blocking part of Android Stage 1 CI and of the required Stage 1 CI gate. The same audit is mirrored locally by the fast pre-PR verification script, together with the other deterministic Stage 1 checks that script already runs ([ADR 0042](0042-agent-invariants-live-in-agents-md.md)). A local pass is not a substitute for the emulator inventory ([ADR 0040](0040-full-inventory-emulator-gate-before-merge.md)) or for the checks that need a built release artifact ([ADR 0043](0043-release-parity-static-gates.md)).

An invariant is enforced only when a machine can check it. Advice that is not machine-checkable stays with human review. An AI review, if anyone wants one, happens outside required CI and cannot block or unblock a merge.

This record qualifies [ADR 0043](0043-release-parity-static-gates.md). The three blocking release-parity checks in that record stay. The automated review that posted warning notes and left the build green does not. Error-level repository invariants still fail the build, inside Stage 1, with no comment step.

## Consequences

- Pull-request workflows expose fewer secrets and do not need permission to write comments or reviews.
- The merge gate does not depend on a model, a network call to a model vendor, or a step that is allowed to fail. The same diff fails the same way on CI and in the local fast script.
- There is no standing automated review comment on a pull request. Reviewers read the failing check when an invariant breaks.
- A rule that cannot be expressed as a deterministic check is not a merge gate. Adding an enforced invariant means adding a check that the Stage 1 job and the local fast script both run.
- Blast radius, hub overlap, and similar review advice from [ADR 0043](0043-release-parity-static-gates.md) are no longer posted by CI. They remain review judgment, not a green or red check.
- The emulator inventory, nightly newer-API smoke, and release packaging gates are unchanged.

## Alternatives considered

- **Keep the automated review as a non-blocking comment, with the model call allowed to fail.** Rejected. A best-effort model step still needs a vendor key and permission to write on the pull request, and a comment that sometimes appears is not a gate anyone can trust.
- **Keep the model review as a required check.** Rejected. A required model call is flaky, non-deterministic, and can disagree with itself on the same diff. Merge gating stays on checks that have one answer.
- **Drop the invariant audit along with the review workflow.** Rejected. The audit is the machine-checkable half of the old workflow. It belongs in Stage 1, where a failure blocks, and in the local fast script, where an author sees it before opening the pull request.
- **Leave the audit only in the local script.** Rejected. A local script is not branch protection. The required Stage 1 gate is what blocks merge ([ADR 0040](0040-full-inventory-emulator-gate-before-merge.md) makes the same distinction for the emulator inventory).
