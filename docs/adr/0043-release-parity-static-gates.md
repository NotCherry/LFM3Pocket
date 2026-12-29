# ADR 0043 — Release-parity static gates before merge

- Status: Accepted
- Date: 2026-11-30
- Related: [#360](https://github.com/NotCherry/LFM3Pocket/pull/360), [#344](https://github.com/NotCherry/LFM3Pocket/pull/344), [ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md), [ADR 0023](0023-layered-test-timeouts.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [ADR 0037](0037-release-on-merge-keep-five.md), [ADR 0003](0003-turn-write-ahead.md), [ADR 0031](0031-history-fts-offline-search.md), [ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md), [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md)
- Amended: 2026-12-06 ([#393](https://github.com/NotCherry/LFM3Pocket/pull/393), [#395](https://github.com/NotCherry/LFM3Pocket/pull/395), [ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md) — §4 no longer posts review notes on the pull request; error-level invariants still fail the unit job when that job runs)

## Context

Debug builds and the JVM suite run unminified. The release build shrinks with R8. Entry points that native code or the platform reach only by reflection can be renamed or removed while every unminified test stays green. That happened: a minified release dropped a JNI callback native code looks up by name, and the release app lost that path ([#344](https://github.com/NotCherry/LFM3Pocket/pull/344)).

The same surface is larger than one callback. It includes JNI bridges, classes native code loads by name, WorkManager workers (the platform constructs them by reflection), and Room database, DAO, and entity types, including the generated database implementation. A hand-written keep rule drifts from that surface as soon as a new callback, worker, or entity appears.

A second release-only failure is API level. The app still runs back to API 26, and the source can name platform APIs that do not exist on every version in that range. Lint was not a blocking gate and kept no empty-debt rule, so a call that throws `NoSuchMethodError` on API 26–32 could merge. Turning a small set of checks into errors found those calls on the first run.

History drifted the same way. The pull-request schema check required two fixed exports (versions 4 and 5) to be non-empty. It did not follow the database version, so a new version could merge without its export, without the consecutive migration declared and registered, or without the migration test reaching that version. Saved turns ([ADR 0003](0003-turn-write-ahead.md)) and offline search ([ADR 0031](0031-history-fts-offline-search.md)) both assume the chain in [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md) is the chain that upgrades a device.

Emulator tiers ([ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md)) and layered timeouts ([ADR 0023](0023-layered-test-timeouts.md)) bound runtime tests. Those runs are unminified, so they do not prove a reflective entry point survived shrinking, and they do not see an API that is missing on an older device until such a device executes it. The packaging gate ([ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md)) checks native alignment, signing, and manifest features. Versioned releases ([ADR 0037](0037-release-on-merge-keep-five.md)) are published only after the release build and its packaging checks succeed, which is the moment a shrink failure has to fail the job, before a version tag is taken.

Wide pull requests are a separate risk. A change that touches many files, more than one hub, or a subsystem whose verification was left behind can still be correct. Reviewers miss that class of edit when a green build is the only signal. The signal belongs in review advice.

## Decision

Three static checks block merge. ~~A fourth posts review advice and leaves the build green.~~ The automated review notes in §4 are no longer posted on the pull request ([ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md)). The blocking checks that need no shrinker output also run on the local fast path, so a local pass matches the pull-request static contract. Code changes run these checks; a docs-only pull request skips the unit and APK jobs, as it already does for the rest of that workflow.

### 1. Reflective entry points survive minification

The reflective surface is discovered from the tree:

- JNI callbacks and fields native code looks up by name, classes native code loads by name, and the methods the Java or Kotlin native bridges declare.
- WorkManager workers, including the constructor the platform instantiates.
- Room database, DAO, and entity types, including the generated database implementation.

Every discovered class and member has an explicit keep rule. The minified release DEX is then inspected to prove those entry points are still present under the names native code and the platform use, and, for JNI lookups, under the same descriptors. The keep-rule check runs on the pull-request path. DEX inspection runs in the APK job on the minified release output, and again in the release workflow on versioned release APKs, before the version tag is created ([ADR 0037](0037-release-on-merge-keep-five.md)). The rolling debug pre-release is outside that DEX inspection. A negative control that drops a JNI callback must fail, so a weakened rule cannot stay green.

### 2. Lint is a blocking API and permission gate, with no baseline

Android Lint fails the pull request. Five checks are errors: `NewApi`, `MissingPermission`, `Instantiatable`, `WrongConstant`, and `DefaultLocale`. The gate lints main sources of the phone debug variant. Test sources are excluded, and code that exists only in another flavor is outside this run. It keeps no baseline of accepted violations: a new finding is fixed in the change that introduces it. `InlinedApi` stays a warning, because versioned permission and API policy already lives in one place ([ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md)). Widening the error set is a separate decision.

### 3. The Room schema and migration chain is complete

The current database version N is read from the database declaration, and schema export stays enabled. The gate requires:

- an exported schema for every version from 1 through N, each file declaring that version and carrying a non-empty identity hash
- every consecutive migration from 1→2 through (N−1)→N declared, registered on the database, and named in the migration test
- the migration test validating through version N
- no exported schema newer than N

That whole chain is the invariant. [`HISTORY_SCHEMA.md`](../HISTORY_SCHEMA.md) remains the description of what each version added.

### 4. High-blast-radius review (withdrawn by ADR 0057)

~~Automated pull-request review posts notes at warning severity.~~ Superseded by [ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md): CI does not post those notes on the pull request. When the audit runs, the same notes can still appear in the job log, and they do not fail the build. Error-level repository invariants still fail the unit job when that job runs. A documentation-only pull request skips that job. ~~A warning is posted when a change touches many files, when it edits more than one hub (the main activity, the chat session, the model runtime, and the native bridge), when JNI, Room, or worker sources change and the keep rules do not, and to map a touched subsystem to the verification that owns it. Blast radius, hub overlap, the keep-rule reminder, and that subsystem map are advice for reviewers.~~ That advice stays with human review. The proof that reflective entry points survived shrinking is the blocking check in section 1.

## Consequences

- A shrink that removes a reflective entry point fails on the pull request’s minified DEX, and again on the versioned release APK, before a tag is created.
- Illegal API use for this error set, missing-permission calls, components that cannot be instantiated, wrong platform constants, and implicit default-locale formatting fail the pull request with an empty debt list. The first run found real `NoSuchMethodError` bugs on API 26–32. The policy is that this error set stays empty.
- Raising the history schema version keeps every prior export, every consecutive migration, and a migration test that reaches the new version.
- ~~A wide or multi-hub change is called out for reviewers, with the verification that owns each touched subsystem. The build stays green when the blocking checks pass.~~ CI no longer posts that advice on the pull request ([ADR 0057](0057-deterministic-invariant-audit-no-ai-pr-review.md)). When the audit runs, the same notes can still appear in the job log, and they do not fail the build. Wide or multi-hub edits stay a matter for human review. The unit job fails when a blocking check fails, including an error-level repository invariant, on a pull request that runs that job.
- The local fast path runs the keep-rule check, the schema-chain check, and lint. The APK job and the versioned release path inspect the minified DEX.
- Emulator tiers stay the runtime gate ([ADR 0012](archive/0012-two-tier-emulator-e2e-gating.md) / [ADR 0040](0040-full-inventory-emulator-gate-before-merge.md)). These checks cover the failures an unminified run does not: a stripped reflective entry point, a lint error in this set, and a broken migration chain.

## Alternatives considered

- **Keep rules as the only shrink check.** Rejected. A rule can name a member the shrinker still removes or renames. The [#344](https://github.com/NotCherry/LFM3Pocket/pull/344) failure was in the minified bytecode.
- **A lint baseline of existing violations.** Rejected. Grandfathered findings stay in the tree, so a green run no longer means this error set is clean.
- **Asserting two fixed schema exports.** This was the previous pull-request check (versions 4 and 5). Rejected. It went stale when the version moved, and it did not require the migration to be registered or the test to reach the current version.
- **Failing the build on blast radius or a multi-hub edit.** Rejected. Size and hub overlap are review signals. The failing checks are the ones with a sharp invariant: the entry point is missing, the API use is illegal, or the migration chain is incomplete.
- **Waiting for a higher-API emulator to catch `NewApi`.** Rejected as the only net. Emulator images above the versions CI already runs remain a separate effort ([ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md)). Lint fails the call on the pull request.
