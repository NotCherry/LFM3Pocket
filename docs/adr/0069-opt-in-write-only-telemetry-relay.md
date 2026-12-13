# ADR 0069 — Opt-in write-only telemetry relay (Cloudflare Worker) and Developer Mode

- Status: Accepted
- Date: 2026-12-13
- Related: [ADR 0004](0004-local-crash-log.md), [ADR 0028](0028-separate-diagnostics-export-from-github-issues.md), [ADR 0033](0033-opt-in-multi-provider-web-search.md), [ADR 0068](0068-local-health-matrix-breadcrumbs-and-watchdog.md), [`DIAGNOSTICS.md`](../DIAGNOSTICS.md)

## Context

[ADR 0068](0068-local-health-matrix-breadcrumbs-and-watchdog.md) added an offline-only local health matrix, persistent breadcrumbs, a parked soft-ANR watchdog, and local integrity auditing. However, developers and willing testers still lack a zero-ADB way to automatically forward crash and health reports to cloud coding sessions.

An earlier prototype (#416) used an always-on, unauthenticated public `ntfy.sh` topic embedded in the APK. Code review identified two fundamental flaws with that approach:
1. **No consent / opt-out**: always-on telemetry contradicts Hanami's offline-first contract, `README.md`, and F-Droid metadata.
2. **Unauthenticated public topic is insecure**: any topic embedded in an APK is trivially extracted via `strings`/`jadx`; without write-only authentication, anyone can read all users' reports and inject forged prompt-injection payloads.

## Decision

Introduce a **strictly opt-in (OFF by default)**, **write-only HTTPS relay** (`POST /v1/report`) backed by a reference Cloudflare Worker (`tools/telemetry-relay/worker.js`):

1. **Strict Opt-In Default (`false`)**:
   - Telemetry upload is **OFF by default** in all builds (including release and F-Droid).
   - Zero network requests and zero outbox files are created while disabled; toggling OFF cancels any queued WorkManager sync and clears the outbox.
   - Enabling telemetry in **Settings → Advanced → Opt-In Diagnostics Relay & Developer Mode** opens an explicit **Consent & Full JSON Preview Dialog** showing the exact redacted JSON payload (including crash log tail, breadcrumbs, health matrix, and metrics) before activating.
2. **Write-Only Edge Relay (No Cross-User Read, No Secrets in APK)**:
   - Clients only know the write-only relay URL (`https://<worker>/v1/report`) configured at build time (`HANAMI_TELEMETRY_RELAY_URL`, empty by default) or overridden in Developer Mode.
   - The Cloudflare Worker (~210 lines) rejects non-`POST` methods, validates whitelisted JSON schema v2 (<= 64 KB) on top-level and nested objects, escapes Markdown & `@mentions` with a dynamic backtick fence, supports Cloudflare's native Rate Limiting binding (`env.RATE_LIMITER`), **strips client IP and forwarding headers**, and forwards reports using server-side Worker Secrets to a private sink (private GitHub repository Issues API or private authenticated ntfy server; Cloudflare R2 is a possible future sink).
   - No admin or read credentials ever ship in the APK.
3. **Privacy-Minimized Payloads**:
   - Uses an ephemeral per-session random ID (never a persistent `installId` or hardware ID).
   - All fields pass through `TelemetryPrivacyGuard` (`<redacted-path>` without filenames, unseparated 9–11 digit/PESEL redaction, secret/email/IP/URI redaction).
4. **Reliable, Race-Free Delivery**:
   - Urgent events deduplicate by fingerprint, publish directly first, and write to `TelemetryOutbox` only on transient failure (re-checking opt-in state before fallback enqueue).
   - `TelemetryOutbox.drain()` atomically claims `.json` → `.sending` and refreshes `mtime` so offline files older than 5 minutes are never reclaimed mid-send.
   - Permanent 3xx/4xx errors (except 408/429) evict poison messages; 429 honors `Retry-After` via a delayed WorkManager `REPLACE` request; 5xx and I/O errors return `Result.retry()`.
   - `TelemetryUploadWorker.doWork()` drains in a bounded loop rather than self-scheduling with `KEEP`.
5. **Prompt-Injection Defense for Cloud-Session CLI (`scripts/telemetry-pull.py`)**:
   - Reads from the private GitHub sink using a local admin token (`HANAMI_TELEMETRY_ADMIN_TOKEN`), never in the APK, wraps every remote report in per-run random-nonce `<<<UNTRUSTED_REMOTE_TELEMETRY_DATA:<nonce>>>>` boundaries, and neutralizes literal `<<<` / `>>>` inside untrusted text.

## Alternatives Considered

- **Unauthenticated public `ntfy.sh` topic:** Rejected (extractable from APK; readable and writable by anyone).
- **Always-on telemetry in all builds:** Rejected (violates offline-first user trust and F-Droid guidelines).
- **Sentry / GlitchTip Envelope API:** Viable future transport behind the same pluggable `RelayPublisher.Transport` interface.
- **100% local-only with no opt-in relay:** Remains the default out-of-the-box behavior for every user who does not opt in.

## Consequences

- **Positive:** Regular users remain 100% offline with zero telemetry traffic. Willing testers and developers get zero-ADB crash & health reporting with write-only isolation and server-side IP stripping.
- **Negative / Risks:**
  - The relay `POST /v1/report` URL is necessarily unauthenticated for opt-in clients; anyone who extracts it from a build configured with `HANAMI_TELEMETRY_RELAY_URL` can submit valid-schema spam up to the Worker's `RATE_LIMITER` binding limit (and potentially hit GitHub's secondary issue-creation rate limit on the private sink repo). Production deployments MUST bind Cloudflare Rate Limiting.
  - Upon acceptance of this ADR, `README.md` (specifically the *"No telemetry"* copy and *Telemetry-Zero* badge) must be updated to reflect optional opt-in diagnostics, and F-Droid reviewers should be consulted on whether an opt-in OFF-by-default crash reporter requires any AntiFeature notice.
