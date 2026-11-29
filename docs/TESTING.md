# Test timeouts

Hung or deadlocked tests must not burn an entire CI job ([ADR 0023](adr/0023-layered-test-timeouts.md)). Limits are layered: Gradle task timeouts (whole suite), JUnit 4 rules or `@Test(timeout=…)` (per test method), and workflow scripts (emulator E2E).

## Emulator E2E infrastructure readiness (CI)

Stage 1 `.github/workflows/build-apk.yml` may start the API 30 emulator twice (at most) when the failure is **pre-test infrastructure** only—e.g. `adb: device offline` or `ServiceNotFoundException` for `input` before connected tests run. Real test failures are never retried.

Before installing APKs or Gradle `connected*AndroidTest`, `.github/scripts/wait-for-emulator-ready.sh` waits for `sys.boot_completed=1`, checks published system services (`input`, `package`, `activity`, `window`), and recovers from offline adb (`adb reconnect`, `adb kill-server` / `start-server`). Every `adb wait-for-device` is wrapped in `timeout` so readiness respects `EMULATOR_READY_TIMEOUT_S` (120s in CI). Connected E2E launches use `-no-snapshot-load` so `android-emulator-runner` does not restore a cached snapshot before system services (e.g. `input`) are published. Failed infrastructure attempt 1 leaves diagnostics under `app/build/ci-artifacts/attempt-1/` before attempt 2 runs.

Worst-case deep tier budget (90m job): pre-E2E assemble (~8m) + up to 2×(`emulator-boot-timeout` 420s + readiness 120s) + `timeout 45m` connected suite + scripted proofs—see [ADR 0023](adr/0023-layered-test-timeouts.md) amendment. Smoke tier uses `timeout 30m` connected; a second infra start is rare.

## Gradle (`app/build.gradle`)

| Task | Mechanism | Timeout | Rationale |
| --- | --- | --- | --- |
| JVM unit (`*UnitTest*`, Gradle `Test` type) | `tasks.withType(Test)` | 10 minutes | JVM job in `.github/workflows/build-apk.yml` fails fast around 12 minutes with jstack; Gradle kills the task first. |
| Connected instrumentation (`connected*AndroidTest`) | `tasks.matching { … }` on `DefaultTask` | 48 minutes | `DeviceProviderInstrumentTestTask` is **not** a `Test` subtype. This mainly protects **local** `connectedSmokeDebugAndroidTest` runs. On CI, `.github/scripts/run-jni-smoke.sh` already wraps Gradle with `timeout 30m` (smoke) or `45m` (deep). |

To raise limits, edit the blocks at the bottom of `app/build.gradle` and keep shell/workflow timeouts aligned.

## JVM unit tests (JUnit 4)

Shared constants live in `app/src/test/java/com/notcherry/lfm3pocket/TestTimeouts.java`:

- **`CONCURRENCY_DEFAULT`** (30 seconds, `withLookingForStuckThread(true)`) — applied via `HanamiConcurrencyUnitTest` for voice session, loopback API, and voice preempt tests. The rule runs the test body on a **worker thread** (good for deadlock dumps; **not** for direct `RuntimePolicy` calls that assume the JVM test runner’s starting thread).
- **`VOICE_UNLOAD_LIFECYCLE_MS`** (90 seconds) — `@Test(timeout=…)` on `VoiceUnloadLifecycleTest`. In JUnit 4 this **also** runs the test body on a separate timer thread (like the `Timeout` rule), not the thread that started the test. That is acceptable here because the tests drive `VoiceActionRuntime` through its own worker and timed waits.
- **`RUNTIME_POLICY_INTERLEAVING_MS`** (30 seconds) — `@Test(timeout=…)` only on `serializedInterleavingsKeepForegroundAndWakeEffectsConsistent`. Same separate-thread behaviour as above; this method is safe because every `RuntimePolicy` mutation goes through the dedicated **policy-owner** executor, not the JUnit timer thread.

`TestTimeoutsSelfTest` applies `SELF_CHECK_RULE` to a hanging `Statement` (no `@Rule` / no `expected=`) to prove the timeout fires in CI.

## Instrumented tests (`androidTest`)

On-device UI tests must stay on the **instrumentation thread**. JUnit 4 `Timeout` rules run the test on another thread and are **not** used for emulator E2E.

Per-method ceilings rely on:

1. **CI shell** — `run-jni-smoke.sh` (`timeout 30m` smoke / `45m` deep).
2. **Gradle** — `connected*AndroidTest` task timeout (48m, mostly for local runs).
3. **Occasional `@Test(timeout=…)`** where already present (e.g. `PromptEncodingNativeTest`).

Intentionally long smoke/deep classes (`GenerationSmokeTest`, `GenerationDeepSmokeTest`, matrix E2E) depend on the suite-level limits above, not per-class rules.

## Raising a limit

1. **JVM concurrency** — bump `TestTimeouts` or extend `HanamiConcurrencyUnitTest`. Do not use a class-level `Timeout` rule or `@Test(timeout=…)` on `RuntimePolicyTest` methods that invoke `RuntimePolicy` directly on the calling thread; use an owner executor (as the interleaving test does) or leave those methods without a per-method wall clock (Gradle still caps the suite).
2. **Voice unload loops** — raise `VOICE_UNLOAD_LIFECYCLE_MS`.
3. **Connected suite** — bump `run-jni-smoke.sh`, the workflow job `timeout-minutes`, and optionally the `connected*AndroidTest` Gradle task together.
4. Document permanent changes in the test class Javadoc or an ADR.

The JVM workflow jstack loop in `build-apk.yml` remains a second line of defence after Gradle and per-test limits.

## Property-based (fuzz) JVM tests

Trust-boundary parsers (`WorkspacePath`, `StrictToolJson`, MCP SSE payload extraction, `MarkdownParser`, `DocumentChunker`) have seeded property tests under `app/src/test/java/com/notcherry/lfm3pocket/*PropertyTest*`. They use a **dependency-free JUnit 4 harness** (`PropertyTestHarness.kt`, ADR 0027 Kotlin-first) with `java.util.Random` — not Jazzer — so the existing JUnit 4 suite and CI inventory stay unchanged (no JUnit 5 / Vintage migration). Property test methods use `@Test(timeout = TestTimeouts.PROPERTY_TEST_MS)` (ADR 0023).

| Control | Purpose |
| --- | --- |
| `-Phanami.propertyTest.iterations=N` (Gradle) | Forwards `hanami.propertyTest.iterations` to the unit-test JVM (default **200** locally if unset). |
| `-Phanami.propertyTest.seed=S` (Gradle) | Forwards `hanami.propertyTest.seed` (global base; each case uses `S ^ caseName.hashCode` unless overridden). |
| `-Phanami.propertyTest.seed.<caseName>=S` (Gradle) | Forwards per-case seed (exact `Random` seed — use this to reproduce a failure). |
| IDE | Set the same `hanami.propertyTest.*` system properties on the run configuration. |

Each property failure prints a **full Gradle re-run line** with `-Phanami.propertyTest.seed.<caseName>=…` and `--tests '…'`. Example:

`gradle :app:testSmokeDebugUnitTest -Phanami.skipNative=true -Phanami.propertyTest.iterations=500 -Phanami.propertyTest.seed.workspacePathJail=123456789 --tests 'com.notcherry.lfm3pocket.WorkspacePathPropertyTest.traversalFocusedPathsEnforceJailWithAcceptanceFloor'`

CI runs **500** iterations per property case on pull requests; the scheduled workflow uses **2000** and a **varying global seed** (`github.run_id`, echoed in `ci-diag/property-test-seed.txt` when present).
