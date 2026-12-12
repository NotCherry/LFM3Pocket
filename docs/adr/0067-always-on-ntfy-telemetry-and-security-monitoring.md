# ADR 0067 — Always-on privacy-preserving telemetry (`ntfy.sh`), feature health matrix, and security anomaly monitoring

- Status: Accepted
- Date: 2026-12-11
- Amends: [ADR 0004](0004-local-crash-log.md), [ADR 0028](0028-separate-diagnostics-export-from-github-issues.md)
- Related: [`DIAGNOSTICS.md`](../DIAGNOSTICS.md), [`always-on-ntfy-monitoring-design.md`](../plans/always-on-ntfy-monitoring-design.md), [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md)

## Context

Previously, Hanami recorded crash logs (`files/crash-log.txt`) and local timing breadcrumbs (`files/diagnostics.ndjson`) strictly on-device ([ADR 0004](0004-local-crash-log.md)) and relied on manual share/paste/LAN flows ([ADR 0028](0028-separate-diagnostics-export-from-github-issues.md)) or tethered ADB sessions to inspect failures.

In practice, that created four major blind spots for real-world reliability and cloud-based development:

1. **Silent/random crashes and soft freezes went unnoticed** unless the user manually opened Settings → Crash log and exported a report.
2. **No subsystem health visibility ("what works vs. what doesn't")**: reports lacked a live pass/fail matrix across LLM runtime, vision projector, STT, TTS, dictation, diarization, Room DB, attachments, model import, tools, workspace, search, and MCP.
3. **Cloud coding sessions cannot attach USB/ADB**: remote/autonomous development workflows need a zero-ADB channel to receive crashes, run health self-checks, and pull structured diagnostic bundles directly.
4. **No malicious-action or tampering visibility**: repackaged APKs, instrumentation/hooking (Frida/Xposed/debugger), path-traversal/file-bomb attempts, exported-intent abuse, and unauthorized LAN-viewer probing were either invisible or silently discarded.

## Decision

Introduce a dedicated Kotlin telemetry & security monitoring subsystem (`com.notcherry.lfm3pocket.telemetry`) that is **always enabled across all builds** and pushes strictly sanitized, zero-PII diagnostic and security events to `https://ntfy.sh/<private-topic>`.

### 1. Strict Zero-PII Privacy Boundary (`TelemetryPrivacyGuard`)
Every event passes through an allowlist + sanitizer before touching disk or the network:
- **Never collected**: chat prompts, assistant replies, attachments/document text, contacts, calendar titles, tool argument values, hardware IMEI/Android ID, or unredacted user paths.
- **Always redacted**: Bearer tokens, API keys, URL credentials/query secrets, emails, phone numbers, IP addresses, and absolute paths (`/data/user/0/...`, `/storage/emulated/0/...`).
- **Random per-install ID**: a random 12-hex-character install correlation ID stored in app-private prefs (rotatable via Clear).

### 2. Continuous Monitoring & Feature Health Matrix
- **Crash & Process Exit Capture**: hooks `CrashLog` uncaught exceptions and Android 11+ `ApplicationExitInfo` (`CRASH_NATIVE`, `ANR`, `LOW_MEMORY`, `SIGNALED`, `EXCESSIVE_RESOURCE`, Android 17 `MemoryLimiter`).
- **Main-Thread Soft-ANR Watchdog (`SoftAnrWatchdog`)**: daemon monitor detects foreground main-thread stalls (> 4.5s, skipped when a debugger is attached) and captures the main-thread stack trace + active subsystem state.
- **Persistent Breadcrumbs (`BreadcrumbStore`)**: 100-entry structured ring buffer flushed asynchronously to `files/telemetry-breadcrumbs.ndjson` on a dedicated `hanami-telemetry-io` thread (never `runtime.worker()`), so even hard native `SIGSEGV`/LMK kills preserve the exact sequence leading up to process death.
- **Feature Health Matrix (`FeatureHealthRegistry`)**: tracks `UNKNOWN` / `HEALTHY` / `DEGRADED` / `FAILED` status, latency, failure counts, and active backend across 14 subsystems.

### 3. Observe-and-Alert Security & Tamper Detection (`SecurityAnomalyDetector`)
- **Non-blocking integrity audit** (runs off main thread at startup): APK signing certificate SHA-256 comparison (against optional build-time `HANAMI_EXPECTED_SIGNING_SHA256`), installer package source, debugger/TracerPid, and `/proc/self/maps` instrumentation probes (`frida`, `xposed`, `lsposed`, `substrate`).
- **Active abuse hooks**: rejects unsafe inputs (path traversal, oversized/malformed imports, unauthorized LAN viewer token bursts) and emits urgent (`Priority: 5`, tags `rotating_light,shield`) `SECURITY_ANOMALY` alerts without bricking rooted or developer phones.

### 4. Offline-Resilient `ntfy.sh` Delivery & Zero-ADB Developer Mode
- **HTTPS-only `ntfy.sh` transport (`NtfyPublisher`)**: uses `HttpURLConnection` (zero new Gradle dependencies), strictly pinned to `https://ntfy.sh/<topic>`. Payloads <= 3.8 KB send as Markdown POST bodies; larger diagnostic bundles send as `PUT` attachments (`Filename: hanami-<category>-<ts>.md`).
- **Build-time private topic + Developer Mode override**: default topic is injected at build time via `-Phanami.ntfyTopic` / `HANAMI_NTFY_TOPIC` (with a high-entropy built-in fallback), and can be overridden at runtime in **Settings → Advanced → Developer Mode & Live Monitoring**.
- **Persistent Outbox + WorkManager (`TelemetryOutbox`, `TelemetryUploadWorker`)**: deduplicates by `(category, fingerprint)`, rate-limits non-critical pushes to respect `ntfy.sh` quotas, caps queue at 50 files / 2 MB, and syncs via WorkManager when `NetworkType.CONNECTED`.
- **Cloud-Session Tooling**: one-tap **Send Snapshot to ntfy**, **Copy Cloud-Chat Bundle**, **Run Health Self-Check**, and zero-dependency `scripts/ntfy-pull.py` for autonomous/cloud-session triage without ADB.

## Consequences

- **Positive:**
  - Random crashes, native aborts, soft ANRs, subsystem regressions, and tampering/abuse attempts surface automatically in `ntfy.sh` within seconds—no USB/ADB or manual user export needed.
  - Every report includes a 14-subsystem health matrix and persistent pre-crash breadcrumb trail.
  - Zero net lines added to `MainActivity.java`; zero new Gradle dependencies; zero PII transmitted.
- **Negative / Risks:**
  - `ntfy.sh` public topics without auth rely on topic secrecy; release builds must inject a high-entropy secret topic via `HANAMI_NTFY_TOPIC`.
  - Always-on network pushes consume minimal background data when errors occur; strict deduplication and rate limiting prevent loops from spamming or draining battery.
  - `LocalDiagnostics.uploadsTelemetry()` remains `false` for the raw on-device timing file; only the sanitized `telemetry/` pipeline transmits to `ntfy.sh`.
