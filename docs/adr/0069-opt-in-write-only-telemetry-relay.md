# ADR 0069 — Opt-in write-only telemetry relay (Cloudflare Worker) and Developer Mode

- Status: Proposed
- Date: 2026-12-13
- Related: [ADR 0004](0004-local-crash-log.md), [ADR 0028](0028-separate-diagnostics-export-from-github-issues.md), [ADR 0033](0033-opt-in-multi-provider-web-search.md), [ADR 0068](0068-local-health-matrix-breadcrumbs-and-watchdog.md), [`DIAGNOSTICS.md`](../DIAGNOSTICS.md)

## Context

[ADR 0068](0068-local-health-matrix-breadcrumbs-and-watchdog.md) added an offline-only local health matrix, persistent breadcrumbs, a parked soft-ANR watchdog, and local integrity auditing. However, developers and willing testers still lack a zero-ADB way to automatically forward crash and health reports to cloud coding sessions.

An earlier prototype (#416) used an always-on, unauthenticated public `ntfy.sh` topic embedded in the APK. Code review identified two fundamental flaws with that approach:
1. **No consent / opt-out**: always-on telemetry contradicts Hanami's offline-first contract, `README.md`, and F-Droid metadata.
2. **Unauthenticated public topic is insecure**: any topic embedded in an APK is trivially extracted via `strings`/`jadx`; without write-only authentication, anyone can read all users' reports and inject forged prompt-injection payloads.

## Decision

Introduce an **strictly opt-in (OFF by default)**, **write-only HTTPS relay** (`POST /v1/report`) backed by a reference Cloudflare Worker (`tools/telemetry-relay/worker.js`):

1. **Strict Opt-In Default (`false`)**:
   - Telemetry upload is **OFF by default** in all builds (including release and F-Droid).
   - Zero network requests and zero outbox files are created while disabled.
   - Enabling telemetry in **Settings → Advanced → Developer Mode & Opt-In Telemetry** opens an explicit **Consent & Sanitized Preview Dialog** showing a live redacted sample report before activating.
2. **Write-Only Edge Relay (No Cross-User Read, No Secrets in APK)**:
   - Clients only know the public write-only relay URL (`https://<worker>/v1/report`) configured at build time (`HANAMI_TELEMETRY_RELAY_URL`, empty by default) or overridden in Developer Mode.
   - The Cloudflare Worker rejects non-`POST` methods, validates strict JSON schema (<= 64 KB), rate-limits per IP, **strips client IP and forwarding headers**, and forwards reports using server-side secret credentials to a private sink (private GitHub repository, Cloudflare R2, or authenticated private ntfy).
   - No admin or read credentials ever ship in the APK.
3. **Privacy-Minimized Payloads**:
   - Uses an ephemeral per-session random ID (never a persistent `installId` or hardware ID).
   - All fields pass through `TelemetryPrivacyGuard` (`<redacted-path>` without filenames, unseparated 9–11 digit/PESEL redaction, secret/email/IP/URI redaction).
4. **Reliable, Race-Free Delivery**:
   - Urgent events attempt direct publish first and write to `TelemetryOutbox` only on failure; `TelemetryOutbox.drain()` atomically claims `.json` → `.sending` before sending.
   - Permanent 4xx errors (except 429) evict poison messages instead of blocking the FIFO queue; 429 (`Retry-After`), 5xx, and I/O failures release `.sending` back to `.json` for WorkManager retry.
   - `TelemetryUploadWorker.doWork()` drains in a bounded loop rather than self-scheduling with `KEEP`.
5. **Prompt-Injection Defense for Cloud-Session CLI (`scripts/telemetry-pull.py`)**:
   - Reads from the private sink using a local admin token (`HANAMI_TELEMETRY_ADMIN_TOKEN`), never in the APK, and frames every remote report inside `<<<UNTRUSTED_REMOTE_TELEMETRY_DATA>>>` boundaries.

## Alternatives Considered

- **Unauthenticated public `ntfy.sh` topic:** Rejected (extractable from APK; readable and writable by anyone).
- **Always-on telemetry in all builds:** Rejected (violates offline-first user trust and F-Droid guidelines).
- **Sentry / GlitchTip Envelope API:** Viable future transport behind the same pluggable `RelayPublisher.Transport` interface; Cloudflare Worker relay was selected first for $0 free-tier cost, full control over IP stripping, and direct forwarding to private GitHub/R2/ntfy sinks.
- **100% local-only with no opt-in relay:** Remains the default out-of-the-box behavior for every user who does not opt in.

## Consequences

- **Positive:** Regular users and F-Droid installs remain 100% offline with zero telemetry traffic. Willing testers and developers get zero-ADB crash & health reporting with write-only isolation and server-side IP stripping.
- **Negative / Risks:** Maintainer deploys the ~90-line Cloudflare Worker once (free tier) and sets `HANAMI_TELEMETRY_RELAY_URL` in CI secrets if desired.
