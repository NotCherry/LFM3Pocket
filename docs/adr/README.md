# Architecture decision records

ADRs record durable product and architecture decisions: why a choice was made and what follows from it. Screen recipes stay in [`DESIGN.md`](../DESIGN.md). Class names, parameters, and line numbers stay in the code.

## Numbering

One file per decision: `NNNN-kebab-title.md`. Do not renumber an accepted record. A decision that is replaced keeps its number; the replacement is a new record that points at it.

Numbers **0003–0005** and **0007** were drafted on branches that never merged. This index fills them from the code on `main` and marks those records reconstructed retrospectively. **0008** and **0009** stay unused. See [Numbering gaps](#numbering-gaps).

## Template

```markdown
# ADR NNNN — Title

- Status: Proposed | Accepted | Accepted (reconstructed retrospectively) | Superseded by ADR-NNNN
- Date: YYYY-MM-DD
- Related: [#NNN](https://github.com/NotCherry/LFM3Pocket/pull/NNN), [ADR MMMM](MMMM-other.md), [`TOPIC.md`](../TOPIC.md)
- Amended: YYYY-MM-DD ([#NNN](https://github.com/NotCherry/LFM3Pocket/pull/NNN) short note)

## Context

## Decision

## Consequences

## Alternatives considered
```

Older files (for example [0002](0002-interface-size-density.md) and [0006](0006-voice-actions-loop.md)) use a `## Status` heading instead of the `- Status:` bullet. New records should prefer the bullet form above.

## Index

| ADR | Title | Status |
| --- | --- | --- |
| [0001](0001-arm64-dotprod-and-kv-residency.md) | arm64 DOTPROD kernels and text KV residency | Accepted (§1–§2 superseded by [0048](0048-dynamic-arm64-cpu-variants.md); §4 is the SoC thread policy, [#374](https://github.com/NotCherry/LFM3Pocket/pull/374); speculative verification renamed by [0054](0054-stacked-lossless-speculative-decoding.md)) |
| [0002](0002-interface-size-density.md) | Interface size via density wrap | Accepted (horizontal docks at large font, [0038](0038-large-font-docks-scroll-horizontally.md)) |
| [0003](0003-turn-write-ahead.md) | Write the chat turn before inference | Accepted (reconstructed retrospectively; tool-outcome rollback noted, [#356](https://github.com/NotCherry/LFM3Pocket/pull/356)) |
| [0004](0004-local-crash-log.md) | On-device crash log | Accepted (reconstructed retrospectively) |
| [0005](0005-prepare-vision-images.md) | Prepare vision images before the projector | Accepted (reconstructed retrospectively) |
| [0006](0006-voice-actions-loop.md) | Voice actions loop | Accepted (in-app hold-to-talk in decision 1 superseded by [0059](0059-in-app-voice-tap-to-record.md)) |
| [0007](0007-voice-reminders-workmanager.md) | Local reminders via inexact WorkManager | Accepted (reconstructed retrospectively) |
| 0008 | — | Unused. See below. |
| 0009 | — | Unused. See below. |
| [0010](0010-tiny-voca-english-tts.md) | Optional English tiny-voca TTS | Accepted |
| [0011](0011-ngram-mod-prompt-lookup.md) | ngram-mod prompt lookup | Accepted (amended by [0054](0054-stacked-lossless-speculative-decoding.md) §1 and §3: ngram-mod replaced by an in-repo adaptive suffix drafter; opt-in neural draft model added) |
| [0012](0012-two-tier-emulator-e2e-gating.md) | Two-tier emulator E2E gating | Accepted (stress gate superseded by [0030](0030-retire-deep-tier-flake-triage-stress-gate.md); pull-request smoke superseded by [0040](0040-full-inventory-emulator-gate-before-merge.md)) |
| [0013](0013-atlas-color-tokens-ci-hex-guard.md) | Atlas color tokens and the CI hex guard | Accepted |
| [0014](0014-calendar-tools-picked-calendar.md) | Calendar tools and the picked calendar | Accepted (reconstructed retrospectively) |
| [0015](0015-loopback-api-local-only.md) | Loopback API is local, bounded, and cannot approve | Accepted (reconstructed retrospectively) |
| [0016](0016-runtime-policy-owner-thread.md) | Runtime policy mutations stay on the owner thread | Accepted (reconstructed retrospectively) |
| [0017](0017-message-tools-open-composer.md) | Message tools open a composer; Hanami does not send | Accepted (reconstructed retrospectively) |
| [0018](0018-notification-list-opt-in.md) | Notification listing is opt-in, allowlisted, and untrusted | Accepted (reconstructed retrospectively) |
| [0019](0019-explicit-conversation-compact.md) | Conversation compact is explicit; the transcript stays | Accepted (reconstructed retrospectively) |
| [0020](0020-untrusted-local-documents.md) | Attached documents are untrusted and cannot propose tools | Accepted (reconstructed retrospectively; amended by [0025](0025-taint-aware-tool-confirmation.md) and [0035](0035-local-workspace-deferred-tools-pdf.md)) |
| [0021](0021-optional-cactus-whistle-stt.md) | Optional Cactus Whistle STT | Accepted |
| [0022](0022-background-model-downloads.md) | Background model downloads (UIDT / WorkManager) | Accepted |
| [0023](0023-layered-test-timeouts.md) | Layered test timeouts | Accepted |
| [0024](0024-settings-section-controllers.md) | Settings UI as section controllers behind a settings host | Accepted |
| [0025](0025-taint-aware-tool-confirmation.md) | Taint-aware tool confirmation | Accepted |
| [0026](0026-android-12-to-17-compatibility-and-permission-gates.md) | Android 12–17 compatibility, 16 KB page-size packaging, and versioned permission gates | Accepted (nightly API 35 smoke recorded in [0041](0041-nightly-api-35-smoke-and-ci-blocker.md)) |
| [0027](0027-kotlin-first-adoption-and-incremental-migration.md) | Kotlin-first adoption for new modules and incremental Java migration | Accepted |
| [0028](0028-separate-diagnostics-export-from-github-issues.md) | Separate diagnostics export from lightweight multi-purpose GitHub issue flows | Accepted (settings heading amended, [#355](https://github.com/NotCherry/LFM3Pocket/pull/355)) |
| [0029](0029-play-protect-sideload-notification-listener.md) | Omit NotificationListenerService from GitHub sideload APKs | Accepted |
| [0030](0030-retire-deep-tier-flake-triage-stress-gate.md) | Retire the deep-tier flake-triage stress gate | Accepted |
| [0031](0031-history-fts-offline-search.md) | Offline FTS index for saved chat history | Accepted (stroke-letter query fallback, [#356](https://github.com/NotCherry/LFM3Pocket/pull/356)) |
| [0032](0032-property-based-tests-for-trust-boundary-parsers.md) | Property-based tests for trust-boundary parsers | Accepted (amended by [0044](0044-mcp-protocol-version-negotiation.md)) |
| [0033](0033-opt-in-multi-provider-web-search.md) | Opt-in multi-provider web search | Accepted (reconstructed retrospectively) |
| [0034](0034-reasoning-level-and-history.md) | Reasoning level, native thinking budget, and history | Accepted (reconstructed retrospectively; amended by [0061](0061-context-ceiling-128k-and-auto-answer-room.md) decisions 1 and 3: Auto and the explicit caps keep room for the visible answer) |
| [0035](0035-local-workspace-deferred-tools-pdf.md) | Local workspace vault, deferred tools, and on-device PDF text | Accepted (reconstructed retrospectively; amended by [0046](0046-bounded-tool-loop-and-greeting-bypass.md) and [0055](0055-workspace-fs-write-and-mcp-tool-promotion.md)) |
| [0036](0036-mcp-shortcuts-and-offline-contacts.md) | Open MCP client, local shortcuts, and offline contacts | Accepted (reconstructed retrospectively; amended by [0044](0044-mcp-protocol-version-negotiation.md) and [0055](0055-workspace-fs-write-and-mcp-tool-promotion.md)) |
| [0037](0037-release-on-merge-keep-five.md) | Release on every non-docs merge, and keep five GitHub Releases | Accepted (reconstructed retrospectively) |
| [0038](0038-large-font-docks-scroll-horizontally.md) | Large-font docks scroll horizontally instead of stacking | Accepted |
| [0039](0039-edge-to-edge-insets-and-ime.md) | Edge-to-edge insets consumed once; media dock yields to the keyboard | Accepted |
| [0040](0040-full-inventory-emulator-gate-before-merge.md) | Full-inventory emulator gate before merge | Accepted |
| [0041](0041-nightly-api-35-smoke-and-ci-blocker.md) | Nightly API 35 smoke and a standing CI-blocker issue | Accepted |
| [0042](0042-agent-invariants-live-in-agents-md.md) | Agent invariants live in AGENTS.md | Accepted (local pre-PR check qualified by [0057](0057-deterministic-invariant-audit-no-ai-pr-review.md)) |
| [0043](0043-release-parity-static-gates.md) | Release-parity static gates before merge | Accepted (advisory notes no longer posted on the pull request, [0057](0057-deterministic-invariant-audit-no-ai-pr-review.md)) |
| [0044](0044-mcp-protocol-version-negotiation.md) | MCP protocol version negotiation | Accepted |
| [0045](0045-background-system-prompt-kv-prewarm.md) | Background system-prompt KV pre-warm after model load | Accepted (resource-gated, [#370](https://github.com/NotCherry/LFM3Pocket/pull/370); prompt-budget qualified by [0046](0046-bounded-tool-loop-and-greeting-bypass.md)) |
| [0046](0046-bounded-tool-loop-and-greeting-bypass.md) | Bounded tool loop and greeting bypass | Accepted |
| [0047](0047-quiet-chat-dock-and-normal-advanced-settings.md) | Quiet chat dock, Normal/Advanced Settings modes, and Enhanced Stillwater geometry | Accepted (partially supersedes [0038](0038-large-font-docks-scroll-horizontally.md); amends [0024](0024-settings-section-controllers.md); in-app Voice input gesture clarified by [0059](0059-in-app-voice-tap-to-record.md)) |
| [0048](0048-dynamic-arm64-cpu-variants.md) | Dynamic multi-variant ARM64 CPU backends (`GGML_BACKEND_DL`) | Accepted (supersedes arm64 static ISA gate in [0001](0001-arm64-dotprod-and-kv-residency.md) §1–§2; amended [#378](https://github.com/NotCherry/LFM3Pocket/pull/378); amended by [0053](0053-targeted-arm64-release-apks.md); startup GPU probe superseded by [0051](0051-opt-in-vulkan-gpu-backend.md) and [0052](0052-opt-in-adreno-opencl-backend.md)) |
| [0049](0049-offline-arm-kleidiai.md) | Offline-vendored Arm KleidiAI micro-kernels (`GGML_CPU_KLEIDIAI`) | Accepted (amended [#378](https://github.com/NotCherry/LFM3Pocket/pull/378)) |
| [0050](0050-ndk-r29-and-llamacpp-b12927-toolchain.md) | Android NDK r29 (`29.0.14206865`) and `llama.cpp b12927` toolchain upgrade | Accepted |
| [0051](0051-opt-in-vulkan-gpu-backend.md) | Opt-in Vulkan GPU backend (`libggml-vulkan.so`) with lazy `dlopen` and Arm Mali cooperative-matrix guard | Accepted (CPU-only device list qualified by [0054](0054-stacked-lossless-speculative-decoding.md): empty accelerator list, so the context keeps its threadpool) |
| [0052](0052-opt-in-adreno-opencl-backend.md) | Opt-in Qualcomm Adreno OpenCL backend (`libggml-opencl.so`) with strict device capability gate | Accepted |
| [0053](0053-targeted-arm64-release-apks.md) | Targeted 4-APK ARM64 GitHub Releases with baseline CPU fallback | Accepted (amends [0048](0048-dynamic-arm64-cpu-variants.md): target variant(s) plus mandatory `android_armv8.0_1`; fail-closed release vs [0037](0037-release-on-merge-keep-five.md)) |
| [0054](0054-stacked-lossless-speculative-decoding.md) | Stacked lossless speculative decoding | Accepted (amends [0011](0011-ngram-mod-prompt-lookup.md) §1 and §3: ngram-mod replaced by an in-repo adaptive suffix drafter; opt-in neural draft model added) |
| [0055](0055-workspace-fs-write-and-mcp-tool-promotion.md) | Confirmed workspace `fs_write` and bounded direct MCP tool promotion | Accepted (amends [0035](0035-local-workspace-deferred-tools-pdf.md) and [0036](0036-mcp-shortcuts-and-offline-contacts.md): confirmed creation of a new file of any type, never overwriting and never into hidden dot-folders; a few enabled MCP or shortcut tools are offered directly; cleartext HTTP only to loopback (narrows [0036](0036-mcp-shortcuts-and-offline-contacts.md) §4 private-LAN HTTP opt-in)) |
| [0056](0056-model-library-projector-pool-and-startup-default.md) | Unified model & projector library, startup default modes, and storage retention | Accepted |
| [0057](0057-deterministic-invariant-audit-no-ai-pr-review.md) | Deterministic invariant audit; no AI pull-request review | Accepted |
| [0058](0058-storage-linked-models-read-via-open-saf-descriptors.md) | Storage-linked models are read via open SAF descriptors | Accepted |
| [0059](0059-in-app-voice-tap-to-record.md) | In-app voice input is tap-to-record | Accepted (partially supersedes in-app hold-to-talk in [0006](0006-voice-actions-loop.md) decision 1) |
| [0060](0060-optional-tstt-c99-stt.md) | Optional tstt C99 offline speech-to-text | Accepted |
| [0061](0061-context-ceiling-128k-and-auto-answer-room.md) | 128k context ceiling and Auto answer room | Accepted (context ceiling 512–131072, step 256, default 4096; amends [0034](0034-reasoning-level-and-history.md) decisions 1 and 3: Auto keeps room for the visible answer and may draft until a think block opens; explicit caps share that reservation) |
| [0062](0062-on-device-dictation-and-speaker-annotation.md) | On-device dictation and multi-speaker annotation studio | Accepted (Phase 2 diarization implemented by [0066](0066-on-device-neural-speaker-diarization.md); sherpa-onnx follow-up in Consequences replaced by direct ONNX Runtime execution; live captions extended by [0067](0067-live-streaming-asr-and-diarization.md)) |
| [0063](0063-dictation-offline-asr-reuse.md) | Dictation Studio offline ASR reuse (`tstt` / Cactus Whistle) | Accepted (amended by [0065](0065-parakeet-tdt-v3-multilingual-asr.md) §1 for optional multilingual Parakeet TDT v3) |
| [0064](0064-dictation-external-audio-import.md) | Dictation Studio offline external audio file import | Accepted |
| [0065](0065-parakeet-tdt-v3-multilingual-asr.md) | Offline Polish & 25-language ASR via Parakeet TDT 0.6B v3 INT8 (ONNX Runtime) | Accepted (amends [0063](0063-dictation-offline-asr-reuse.md) §1; live streaming captions extended by [0067](0067-live-streaming-asr-and-diarization.md)) |
| [0066](0066-on-device-neural-speaker-diarization.md) | On-device neural speaker diarization (pyannote-3.0 + 3D-Speaker CAM++ via ONNX Runtime) | Proposed (implements [0062](0062-on-device-dictation-and-speaker-annotation.md) Phase 2; pending on-device benchmarks; speech-region detection amended by [0070](0070-dictation-nondestructive-audio-conditioning.md); experimental live labels extended by [0067](0067-live-streaming-asr-and-diarization.md)) |
| [0067](0067-live-streaming-asr-and-diarization.md) | Real-time live streaming ASR and experimental live diarization | Proposed (pending on-device acceptance benchmarks; extends [0062](0062-on-device-dictation-and-speaker-annotation.md), [0065](0065-parakeet-tdt-v3-multilingual-asr.md), and [0066](0066-on-device-neural-speaker-diarization.md)) |
| [0068](0068-local-health-matrix-breadcrumbs-and-watchdog.md) | On-device feature health matrix, persistent breadcrumbs, soft-ANR watchdog, and local integrity audit | Accepted (100% offline by default; amended by [0069](0069-opt-in-write-only-telemetry-relay.md) for opt-in relay) |
| [0069](0069-opt-in-write-only-telemetry-relay.md) | Opt-in write-only telemetry relay (Cloudflare Worker) and Developer Mode | Accepted (OFF by default; explicit consent + JSON preview dialog) |
| [0070](0070-dictation-nondestructive-audio-conditioning.md) | Non-destructive inference-time audio conditioning | Accepted (implemented in [#413](https://github.com/NotCherry/LFM3Pocket/pull/413); numbered 0070 after [0067](0067-live-streaming-asr-and-diarization.md), [0068](0068-local-health-matrix-breadcrumbs-and-watchdog.md), and [0069](0069-opt-in-write-only-telemetry-relay.md) took the earlier numbers; relates to [0062](0062-on-device-dictation-and-speaker-annotation.md), [0063](0063-dictation-offline-asr-reuse.md), [0065](0065-parakeet-tdt-v3-multilingual-asr.md), and [0066](0066-on-device-neural-speaker-diarization.md)) |

## Numbering gaps

Parallel work in November 2026 claimed numbers on branches that did not all land. Accepted records were not renumbered to close the holes.

| Number | What happened |
| --- | --- |
| 0003, 0004 | Drafted on `cursor/adr-turn-persistence-86f8` (`241d004`, never merged) for write-ahead turns and the crash log. The behavior landed in [#170](https://github.com/NotCherry/LFM3Pocket/pull/170). [0003](0003-turn-write-ahead.md) and [0004](0004-local-crash-log.md) record that behavior as it is on `main`, including later durability fixes. |
| 0005 | Vision preparation was drafted as ADR 0001, then 0002, then 0005 on `cursor/docs-adr-vision-images-7a69` (`73533f2`). That branch is not an ancestor of `main` (a merge onto it was reverted). The behavior landed in [#169](https://github.com/NotCherry/LFM3Pocket/pull/169). [0005](0005-prepare-vision-images.md) records it. |
| 0007 | Drafted on `cursor/voice-v2-reminder-e0c8` (`1f71946`, never merged). A later commit on that branch preferred exact alarms. `main` has the earlier decision: inexact WorkManager, merged in [#219](https://github.com/NotCherry/LFM3Pocket/pull/219). [0007](0007-voice-reminders-workmanager.md) follows `main`, not the unmerged exact-alarm revision. |
| 0008 | Drafted as ADR 0001 (`e7f573f`) and renumbered to 0008 on `cursor/self-hosted-runner-fallback-328e` (`aba364c`) for a cherry-tree self-hosted CI fallback. That branch never merged. Workflows on `main` run on `ubuntu-latest` only. The number stays unused so a future self-hosted decision can take a new number instead of reviving an unmerged draft. |
| 0009 | Never written. No commit adds a file or mentions an ADR 0009. [0010](0010-tiny-voca-english-tts.md) and [0011](0011-ngram-mod-prompt-lookup.md) merged while 0003–0008 were still claimed off `main`, so the sequence jumped. |

One decision from the same period already has its own topic doc, and is now implemented in [ADR 0051](0051-opt-in-vulkan-gpu-backend.md):

- Vulkan offload stays opt-in, with CPU fallback: [`VOICE_GPU_NPU_SPIKE_164.md`](../VOICE_GPU_NPU_SPIKE_164.md) ([#217](https://github.com/NotCherry/LFM3Pocket/pull/217)) and [ADR 0051](0051-opt-in-vulkan-gpu-backend.md).

0069 is the opt-in relay ([0069](0069-opt-in-write-only-telemetry-relay.md)). It is not one of the November 2026 holes above. [0070](0070-dictation-nondestructive-audio-conditioning.md) follows it.

