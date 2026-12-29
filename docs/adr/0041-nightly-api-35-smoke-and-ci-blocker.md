# ADR 0041 — Nightly API 35 smoke and a standing CI-blocker issue

- Status: Accepted
- Date: 2026-11-30
- Related: [#358](https://github.com/NotCherry/LFM3Pocket/pull/358), [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [ADR 0040](0040-full-inventory-emulator-gate-before-merge.md)

## Context

[ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md) keeps an API 30 emulator lane for the versions Hanami already runs in CI, and it calls for a newer lane on API 35 or above, on a 16 KB page-size system image, so install, native load, permission gates, and edge-to-edge layout are exercised on modern Android. The full inventory still runs on the API 30 lane ([ADR 0040](0040-full-inventory-emulator-gate-before-merge.md)).

A red nightly run used to depend on someone noticing and opening an issue. [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) treated that red run as a mainline blocker and left the issue to the author. [#358](https://github.com/NotCherry/LFM3Pocket/pull/358) adds a narrow API 35 smoke to the nightly schedule and has that schedule maintain the issue.

## Decision

1. **Nightly runs the narrow smoke contract on API 35.** The nightly schedule runs that contract — native inference, app boot and the core chat UI, and the settings-restart persistence proof — on Android API 35, in addition to the full inventory on the API 30 lane. A manual dispatch may include the same API 35 smoke. Pull requests and the merge queue stay on the API 30 full inventory ([ADR 0040](0040-full-inventory-emulator-gate-before-merge.md)).

2. **This lane is the narrow contract.** It uses the smoke class list from [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) / [ADR 0040](0040-full-inventory-emulator-gate-before-merge.md). The 16 KB page-size system image in [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md) section 4 remains an open part of that record. A green API 35 smoke run leaves that image, and a full inventory on API 35, still undecided.

3. **Nightly opens, updates, or closes one standing CI-blocker issue.** The nightly run watches the Stage 1 CI gate and the API 35 smoke. A failed gate or a failed API 35 smoke opens a CI-blocker issue if none is open, or comments on the open one. A later nightly run closes that issue when the Stage 1 CI gate succeeded and the API 35 smoke succeeded or was skipped. A skipped API 35 job is not a failure of this alert. A manual dispatch does not open or close the issue. The author of the change that broke nightly still fixes forward or reverts.

## Consequences

- A regression that appears only on API 35 can merge. The next nightly run opens or updates the standing issue. A later nightly run closes it when the Stage 1 CI gate succeeded and the API 35 smoke succeeded or was skipped.
- API 35 smoke adds an emulator run to the nightly schedule and to a manual dispatch that opts in. It adds none to a pull request.
- A green API 35 smoke run shows that the narrow contract passed on that API. It shows nothing about a 16 KB page-size image or about the rest of the inventory on API 35.
- The standing issue tracks the nightly schedule. A red pull request does not open it.

## Alternatives considered

- **Run API 35 on every pull request.** Rejected for this record. The slice that landed is the nightly schedule, with an optional manual dispatch. Pre-merge cost stays on the API 30 full inventory.
- **Run the full inventory on API 35.** Rejected for this record. The nightly addition is the narrow smoke contract.
- **Leave the nightly issue to the author.** Rejected. Nightly now opens, updates, and closes the standing issue so a red schedule is visible without a person filing it. Fixing forward or reverting stays with the author.
