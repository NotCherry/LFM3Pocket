# Local diagnostics (R02)

Hanami records **on-device-only** timing breadcrumbs in app-private storage. Nothing is uploaded.

## What is recorded

| Kind | When | Notes |
| --- | --- | --- |
| `MODEL_LOAD` | After each GGUF load attempt | Duration ms + ok/error detail |
| `FIRST_TOKEN` | When instrumented | Optional; used by operators / future hooks |
| `TURN_COMPLETE` | Stress / operator notes | Stop or completion markers |
| `SPEECH` | Spoken-response timing | Optional PCM size notes |
| `MEMORY` | `Application.onTrimMemory` | Used heap MB + trim level |
| `STRESS` | Unload/reload loops | Emulator stress E2E + manual runs |

File: `files/diagnostics.ndjson` (newline-delimited JSON), in app-private storage. Nothing in this file is uploaded by itself.

## Reading logs without ADB

The user path is **Settings → Crash log** ([#330](https://github.com/NotCherry/LFM3Pocket/pull/330), [ADR 0028](adr/0028-separate-diagnostics-export-from-github-issues.md)):

- **View** the sanitized report in the app.
- **Copy** it to the clipboard.
- **Share / export** it through the system share sheet.
- **Wi-Fi viewer:** an opt-in, read-only server on the local network, gated by a fresh per-session token in the URL. It stops when that screen is left. On Android 17, a build that targets API 37 or newer also needs the local-network permission ([ADR 0026](adr/0026-android-12-to-17-compatibility-and-permission-gates.md)). Current release builds target an earlier API and do not declare that permission yet.
- **Clear** the local crash log and session telemetry.

A paste upload is a separate confirmed action. Opening a GitHub issue does not attach this report; see the section below.

The report may include device and runtime notes, the model file’s base name, recent timing, and the crash tail. It does not include chat prompts or document text. Credential-shaped strings are redacted before copy, share, or paste.

Operators with a debuggable install can still pull the raw file:

```bash
adb shell run-as dev.notcherry.hanami cat files/diagnostics.ndjson
```

## Crash log (local only)

Decision: [ADR 0004](adr/0004-local-crash-log.md). Hanami also keeps `files/crash-log.txt`:

- Last uncaught Java exception (thread name + stack)
- On Android 11+, recent `ApplicationExitInfo` reasons (including native abort / low memory / ANR, and Android 17 `MemoryLimiter:AnonSwap` annotations per [ADR 0026](adr/0026-android-12-to-17-compatibility-and-permission-gates.md))

Open **Settings → Crash log** to view, copy, export/share as text, start the opt-in token-gated Wi-Fi log viewer, or clear. Nothing is uploaded automatically. Those actions are the same zero-ADB path as the section above.

## GitHub issues & opt-in paste uploads

Local log export/copy is separated from lightweight, multi-purpose GitHub issue creation (ideas/features, device-info-only bug reports, device compatibility reports, blank issues, and de-duplicated paste-backed bug reports); see [ADR 0028](adr/0028-separate-diagnostics-export-from-github-issues.md) and [`docs/plans/diagnostics-and-github-issues-plan.md`](plans/diagnostics-and-github-issues-plan.md).

## Always-on `ntfy.sh` telemetry & zero-ADB cloud workflow ([ADR 0067](adr/0067-always-on-ntfy-telemetry-and-security-monitoring.md))

In addition to local files, Hanami runs an always-on, strictly zero-PII monitoring pipeline (`com.notcherry.lfm3pocket.telemetry`) that pushes crash reports, Android 11+ `ApplicationExitInfo` native/LMK/ANR exits, foreground soft-ANR traces, 14-subsystem health failures, and security/tamper anomaly alerts to `https://ntfy.sh/<private-topic>`:

- **Default topic:** injected at build time via `-Phanami.ntfyTopic` / `HANAMI_NTFY_TOPIC` (with a high-entropy built-in fallback) and overridable in **Settings → Advanced → Developer Mode & Live Monitoring**.
- **One-tap Developer Mode actions:** **Send Snapshot to ntfy**, **Copy Cloud-Chat Bundle** (LLM-ready Markdown), **Run Health Self-Check**, and **Test Ping**.
- **Cloud-session / CI reader (no ADB):**
  ```bash
  python3 scripts/ntfy-pull.py --topic <your-private-topic> --since 2h
  python3 scripts/ntfy-pull.py --topic <your-private-topic> --watch
  ```

## Privacy contract

- `LocalDiagnostics.uploadsTelemetry()` remains `false` for the raw on-device timing file (`files/diagnostics.ndjson`).
- `com.notcherry.lfm3pocket.telemetry` (`TelemetryPrivacyGuard`) enforces a strict zero-PII boundary before writing to `files/telemetry-outbox/` or pushing to `https://ntfy.sh/<topic>`: chat messages, user prompts, assistant replies, document contents, contacts, calendar titles, secrets, and absolute user paths are never collected or transmitted.
- Optional paste uploads (`dpaste.org` / `paste.rs`) still run only after explicit user confirmation of the sanitized preview.
- Operators must redact paths/logs before sharing ARM64 evidence.

## ARM64 benchmark report

Physical-device Omni timing follows `docs/ARM64_OMNI_TEST_PROTOCOL.md` (RD-02 first-token latency, RD-03 stop latency, RD-07 speech), and multi-SoC CPU / KleidiAI / opt-in Vulkan throughput tracking follows [`docs/PERF_ARM64.md`](PERF_ARM64.md) ([ADR 0048](adr/0048-dynamic-arm64-cpu-variants.md)–[ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md)). After a device run, attach:

1. Device model, SoC, and Android version
2. GGUF / projector base name & SHA-256
3. **Settings → Advanced → Run speed test** output (`pp 512`, `tg 128 sequential`, `tg 128 ngram-mod`) and **Settings → Crash log → Copy** diagnostics (which includes active CPU backend variant, KleidiAI/SME status, opt-in Vulkan status, thread counts, and `gpuOffload` setting)
4. Pulled `diagnostics.ndjson` (or Wi-Fi viewer export) plus stopwatch / probe JSON for Omni quality cases

Emulator CI proves the recorder + unload/reload/stop/background-mic stress recovery (`DiagnosticsStressE2eTest`), not physical ARM64 throughput.
