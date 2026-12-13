# ADR 0068 — On-device feature health matrix, persistent breadcrumbs, soft-ANR watchdog, and local integrity audit

- Status: Accepted
- Date: 2026-12-13
- Related: [ADR 0004](0004-local-crash-log.md), [ADR 0028](0028-separate-diagnostics-export-from-github-issues.md), [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md), [`DIAGNOSTICS.md`](../DIAGNOSTICS.md)

## Context

Hanami's local crash log ([ADR 0004](0004-local-crash-log.md)) and timing breadcrumbs (`LocalDiagnostics` / `ProcessingTelemetry`) record uncaught Java exceptions, Android 11+ `ApplicationExitInfo`, and recent processing stages, but leave four diagnostic blind spots on-device:

1. **No subsystem health matrix**: reports do not show at a glance which of Hanami's 14 subsystems (LLM runtime, vision projector, STT, TTS, dictation ASR, diarization, Room DB, attachments, model import, tools, workspace, web search, MCP, background service) are healthy, degraded, or failing.
2. **No crash-surviving breadcrumb trail**: in-memory traces vanish on native `SIGSEGV` or Android LMK kills.
3. **No foreground main-thread stall visibility**: short UI freezes (soft ANRs) that do not trigger a full Android ANR kill are invisible.
4. **Incomplete path/identifier redaction**: keeping path basenames can leak personal document names (e.g., `Jan_Kowalski_umowa.pdf`), and unseparated 9–11 digit numbers or `/storage/XXXX-XXXX/` SD-card paths were not redacted.

## Decision

Add a **100% offline, local-only** diagnostic foundation in `com.notcherry.lfm3pocket.telemetry` with **zero network calls** (preserving [ADR 0004](0004-local-crash-log.md), [ADR 0033](0033-opt-in-multi-provider-web-search.md), `README.md`, and F-Droid offline guarantees):

1. **Privacy-Minimized Redaction (`TelemetryPrivacyGuard`)**:
   - Redacts Bearer tokens, API keys, URL credentials/query secrets, emails, formatted and unseparated 9–11 digit numbers (phones/PESEL), non-loopback IPv4 addresses, `content://` URIs, and absolute Android/SD-card/desktop paths (`/data/user/...`, `/storage/emulated/...`, `/storage/XXXX-XXXX/...`) into `<redacted-path>` (preserving at most a safe known file extension, never personal filenames).
   - Uses an **ephemeral per-session random ID** — never a persistent device or install identifier.
2. **Feature Health Matrix (`FeatureHealthRegistry`)**:
   - Tracks `UNKNOWN` / `HEALTHY` / `DEGRADED` / `FAILED`, counts, latency, backend label, and sanitized error code across 14 subsystems.
3. **Crash-Surviving Breadcrumbs (`BreadcrumbStore`)**:
   - 100-entry structured ring buffer flushed asynchronously to `files/telemetry-breadcrumbs.ndjson` on a dedicated low-priority daemon thread (`hanami-telemetry-io`, never `runtime.worker()`).
4. **Parked Monotonic Soft-ANR Watchdog (`SoftAnrWatchdog`)**:
   - Parks cleanly (`Object.wait()`) while the app is backgrounded (zero background wakeups) and uses monotonic `SystemClock.uptimeMillis()` to detect foreground main-thread stalls (> 4.5s, suppressed when a debugger is attached).
5. **Non-Blocking Integrity & Abuse Audit (`SecurityAnomalyDetector`)**:
   - Streams `/proc/self/maps` in a bounded loop (up to 512 KB / 4,000 lines) for hooking libraries, inspects `signingCertificateHistory.lastOrNull()` (APK v3 rotation safe), and records thresholded abuse signals without false-positive alerts on normal LLM tool mistakes (e.g., `/Notes/x.md` or `./notes.md`).
6. **Crash Deduplication & Exact Memory-Trim Filtering (`LocalTelemetryHub`)**:
   - Records only true severe memory trims (`TRIM_MEMORY_RUNNING_CRITICAL` or `>= TRIM_MEMORY_COMPLETE`, never normal `TRIM_MEMORY_UI_HIDDEN` backgrounding).
   - Deduplicates Java uncaught crashes against next-launch `ApplicationExitInfo` `REASON_CRASH` within a 15-second window.
   - Exposes a 1-tap offline **Copy Cloud-Chat Bundle** button in Settings → Crash log.

Any optional network transport (opt-in only, OFF by default) is intentionally deferred to a separate Proposed ADR (ADR 0069).

## Consequences

- **Positive:** Richer on-device forensics (health matrix, pre-crash breadcrumbs, soft-ANR traces, stronger redaction) with zero network traffic, zero new Gradle dependencies, and zero lines added to `MainActivity.java`.
- **Negative / Risks:** Slightly larger local private files (`files/telemetry-breadcrumbs.ndjson`, capped at 100 lines / ~15 KB), cleared cleanly by **Clear logs**.
