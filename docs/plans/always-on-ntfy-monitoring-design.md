# Requirements & Engineering Design: Always-On `ntfy.sh` Telemetry, Health Matrix & Security Monitoring

- **ADR:** [ADR 0067](../adr/0067-always-on-ntfy-telemetry-and-security-monitoring.md)
- **Package:** `com.notcherry.lfm3pocket.telemetry` (Kotlin-first, zero new Gradle dependencies)
- **Companion CLI:** `scripts/ntfy-pull.py` (Python 3 stdlib only)

## 1. Functional Requirements

| ID | Requirement | Acceptance Criteria |
| --- | --- | --- |
| **FR-01** | Continuous crash & exit monitoring | Captures all uncaught Java/Kotlin exceptions and Android 11+ `ApplicationExitInfo` (`CRASH_NATIVE`, `ANR`, `LOW_MEMORY`, `SIGNALED`, `EXCESSIVE_RESOURCE`, Android 17 `MemoryLimiter`) and enqueues them automatically. |
| **FR-02** | Soft-ANR / UI freeze detection | Detects foreground main-thread stalls > 4,500 ms (skipped when debugger attached) and records main-thread stack trace + active subsystem state. |
| **FR-03** | Feature Health Matrix | Tracks `UNKNOWN` / `HEALTHY` / `DEGRADED` / `FAILED`, latency, error code, and active backend across 14 app subsystems. |
| **FR-04** | Crash-surviving breadcrumbs | Persists last 100 structured breadcrumbs to `files/telemetry-breadcrumbs.ndjson` off the inference thread so hard native kills retain pre-death context. |
| **FR-05** | Always-on `ntfy.sh` delivery | Enabled in all builds with build-time default private topic (`HANAMI_NTFY_TOPIC` + high-entropy fallback), HTTPS-only `https://ntfy.sh/<topic>`, persistent offline outbox, WorkManager sync, dedupe, and rate limiting. |
| **FR-06** | Strict zero-PII privacy boundary | Never records chat prompts, assistant replies, attachment/document contents, contacts, calendar titles, or secrets. Property-tested redaction strips tokens, emails, phones, IPs, and absolute paths. |
| **FR-07** | Malicious action & tamper detection | Observe-and-alert startup integrity checks (signing cert SHA-256, installer source, debugger/TracerPid, `/proc/self/maps` hook probes) + runtime abuse hooks (path traversal, malformed/oversized imports, unauthorized LAN viewer token bursts) with urgent `ntfy.sh` alerts. Never bricks rooted/dev phones. |
| **FR-08** | Zero-ADB Developer Mode & Cloud CLI | Advanced Settings card with live status, **Send Snapshot to ntfy**, **Copy Cloud-Chat Bundle**, **Run Health Self-Check**, topic override/test-ping, plus `scripts/ntfy-pull.py` for cloud sessions. |

## 2. Non-Functional Invariants

1. **Inference Thread Isolation**: Never executes on `runtime.worker()` (`hanami-infer`); uses dedicated daemon executor `hanami-telemetry-io` + WorkManager.
2. **Fault Containment**: Every public entry point catches `Throwable` so OOM or telemetry bugs can never crash the host app or lock UI controls.
3. **Zero `MainActivity.java` Growth**: Mounted from `CrashLogSettingsSection` to preserve the strict <= 1,200-line `MainActivity.java` contract.
4. **R8 / Release Parity**: Explicit `-keep` rule in `app/proguard-rules.pro` for `TelemetryUploadWorker`.
5. **Accessibility & Localization**: Zero ad-hoc hex colors (`StillwaterUi` tokens only), `fontScale = 2.0` safe (`StillwaterReadable`), full `en` + `pl` strings.

## 3. Component Breakdown

- `TelemetryBuildConfig.kt` (Gradle-generated): build-time `DEFAULT_NTFY_TOPIC`, `EXPECTED_RELEASE_SIGNING_SHA256`, `GIT_SHA`, `BUILD_FLAVOR`.
- `TelemetryModels.kt`: immutable event, subsystem health, security flag, and JSON/Markdown formatters.
- `TelemetryPrivacyGuard.kt`: allowlist + multi-pattern secret/PII/path redactor.
- `FeatureHealthRegistry.kt`: 14-subsystem live state table.
- `BreadcrumbStore.kt`: bounded 100-entry ring buffer + async NDJSON persistence.
- `SoftAnrWatchdog.kt`: foreground main-thread stall detector.
- `SecurityAnomalyDetector.kt`: startup integrity audit + runtime abuse counters/alerts.
- `TelemetryConfigStore.kt`: `SharedPreferences` config + topic validator + random per-install correlation ID.
- `NtfyPublisher.kt`: HTTPS-only `ntfy.sh` POST/PUT transport with injectable `Transport` seam.
- `TelemetryOutbox.kt` & `TelemetryUploadWorker.kt`: persistent 50-file/2 MB FIFO outbox, 5-minute fingerprint dedupe, rate limiter, WorkManager connected sync.
- `TelemetryHub.kt`: application-wide facade & active Health Self-Check runner.
- `DeveloperModeSettingsSection.kt`: zero-ADB Developer Mode UI card.
- `scripts/ntfy-pull.py`: zero-dependency cloud-session/CI reader with `--poll`, `--watch`, `--dump-dir`, `--self-test`.
