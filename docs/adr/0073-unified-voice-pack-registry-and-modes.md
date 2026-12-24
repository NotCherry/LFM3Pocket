# ADR 0073: Unified Voice Pack Registry, Diagnostics & Extensible Voice Modes

- **Status**: Accepted (2026-12-24)
- **Context**: Hanami previously scattered voice/speech model selection across flat booleans in `DictationAsrStatus`, excluded Nemotron 3.5 Live Streaming ASR from `hasReadyBackend`, silenced diarization failures/empty outputs, recorded zero `LocalDiagnostics` breadcrumbs inside `dictation/`, and had no clean seam for future hands-free voice action modes alongside simple dictation.

## Decision

1. **Unified Capability Registry (`ModelPackRegistry`)**:
   - All Dictation and Chat audio-input packs (`nemotron_live_asr`, `parakeet_v3`, `speaker_diarization`, `nemotron_live_diar`, `tstt_accurate`, `tstt_tiny`, `cactus_whistle`, `omni_audio`) share one typed registry declaring capabilities, approximate size, minimum RAM, prerequisites, and license metadata.
   - Recommendations are installation-aware: an installed pack covering the user's language (including Nemotron 3.5) prevents nagging for another ~671 MB download.
2. **Nemotron Chunked Offline Fallback (`NemotronOfflineFallback`)**:
   - In `DictationAsrChoice.AUTO`, when Parakeet TDT v3 is not installed and Nemotron 3.5 Live Streaming ASR is installed, `OfflineSttDictationEngine` resolves Nemotron as a chunked offline fallback (`reasonCode = "NEMOTRON_ONLY_READY"`, `isFallback = true`), resetting state cleanly between disjoint windows and clamping word timestamps to `[startMs, endMs]`. Explicit `DictationAsrChoice.NEMOTRON_LIVE` returns `EXACT_MATCH` (`isFallback = false`).
3. **Structured Offline Diagnostics (`LocalDiagnostics`)**:
   - Adds `Kind.DICTATION_MODEL`, `Kind.DICTATION_DIARIZE`, and `Kind.DICTATION_TRANSCRIBE` with path/delimiter sanitization via `LocalDiagnostics.sanitizeToken`.
   - Every offline and live diarization outcome (success, empty segments, low-RAM pre-flight skip, OOM, runtime failure) is recorded and mapped to localized human copy.
4. **Diarization Low-RAM Pre-Flight (`NeuralSpeakerDiarizer.preflightCheck`)**:
   - Checks available RAM (`MIN_REQUIRED_AVAIL_MB = 600`) and `lowMemory` before opening `pyannote-3.0` + `CAM++` ONNX sessions, skipping gracefully with `DiarizationOutcome.SkippedLowMemory`.
   - Session-scoped `SessionDiarizationSummary` surfaces an honest fallback notice and scrollable offline diagnostic dialog in `DictationDetailMode`.
5. **Extensible Voice Modes & Opt-In Hands-Free Confirmation (`VoiceSessionMode`, `HandsFreeActionRouter`)**:
   - Introduces `SIMPLE_DICTATION`, `MEETING_DIARIZATION`, and `HANDS_FREE_ASSISTANT` on top of the shared `ModelPackRegistry`, reusing `VoiceConfirmLexicon` (ADR 0006) as the single fail-closed spoken yes/no lexicon.
   - `VoiceConfirmationPolicy`:
     - When `allowVoiceConfirmForAllActions == false` (default): low-risk actions allow spoken confirmation; high-risk actions require screen/touch confirmation (consistent with ADR 0025 taint/risk gating).
     - When `allowVoiceConfirmForAllActions == true` (explicit user opt-in in app options): **all** actions accept spoken confirmation (`"yes"`, `"do it"`, `"tak"`, `"potwierdzam"`, etc.) regardless of risk level. Tainted-turn review rules under ADR 0025 remain a separate orthogonal check until explicitly opted out in the future runtime wiring.

## Consequences

- Nemotron-only users immediately see an honest active setup and can both stream live captions and transcribe recordings offline.
- Every fallback, selection, and diarization failure leaves an auditable offline breadcrumb.
- Future hands-free voice assistant mode plugs into `HandsFreeActionRouter` with zero changes to `ModelPackRegistry` or the redesigned voice models sheet.
