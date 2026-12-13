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
- **Copy Health & Crash Bundle** (offline): copies the redacted subsystem health matrix, recent crash-surviving breadcrumbs (`files/telemetry-breadcrumbs.ndjson`), local soft-ANR/exit/alert events (`files/telemetry-events.ndjson`), and crash log tail ([ADR 0068](adr/0068-local-health-matrix-breadcrumbs-and-watchdog.md)).
- **Share / export** it through the system share sheet.
- **Wi-Fi viewer:** an opt-in, read-only server on the local network, gated by a fresh per-session token in the URL. It stops when that screen is left. On Android 17, a build that targets API 37 or newer also needs the local-network permission ([ADR 0026](adr/0026-android-12-to-17-compatibility-and-permission-gates.md)). Current release builds target an earlier API and do not declare that permission yet.
- **Clear** the local crash log, breadcrumbs, local diagnostic events, and session telemetry.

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

## Opt-in write-only diagnostics relay ([ADR 0069](adr/0069-opt-in-write-only-telemetry-relay.md))

Telemetry upload is **OFF by default** in all builds. Users or developers who explicitly enable **Settings → Advanced → Opt-In Diagnostics Relay & Developer Mode** (after confirming a live sanitized payload preview) can forward redacted crash, ANR, and subsystem health reports to a write-only HTTPS Cloudflare Worker relay (`tools/telemetry-relay/worker.js`) that strips client IPs and forwards to a private sink.

## Privacy contract

- `LocalDiagnostics.uploadsTelemetry()` is always `false` for the on-device timing recorder (`files/diagnostics.ndjson`).
- By default, Hanami performs **zero** telemetry uploads anywhere in the app.
- Optional opt-in diagnostics (`OptInTelemetryController`, OFF by default) send only redacted technical crash/ANR/health reports using an ephemeral per-session ID (no chat messages, prompts, replies, filenames, or persistent device IDs).
- Optional paste uploads (`dpaste.org` / `paste.rs`) run only after explicit user confirmation of the sanitized preview.
- Operators must redact paths/logs before sharing ARM64 evidence.

## ARM64 benchmark report

Physical-device Omni timing follows `docs/ARM64_OMNI_TEST_PROTOCOL.md` (RD-02 first-token latency, RD-03 stop latency, RD-07 speech), and multi-SoC CPU / KleidiAI / opt-in Vulkan throughput tracking follows [`docs/PERF_ARM64.md`](PERF_ARM64.md) ([ADR 0048](adr/0048-dynamic-arm64-cpu-variants.md)–[ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md)). After a device run, attach:

1. Device model, SoC, and Android version
2. GGUF / projector base name & SHA-256
3. **Settings → Advanced → Run speed test** output (`pp 512`, `tg 128 sequential`, `tg 128 ngram-mod`) and **Settings → Crash log → Copy** diagnostics (which includes active CPU backend variant, KleidiAI/SME status, opt-in Vulkan status, thread counts, and `gpuOffload` setting)
4. Pulled `diagnostics.ndjson` (or Wi-Fi viewer export) plus stopwatch / probe JSON for Omni quality cases

Emulator CI proves the recorder + unload/reload/stop/background-mic stress recovery (`DiagnosticsStressE2eTest`), not physical ARM64 throughput.
