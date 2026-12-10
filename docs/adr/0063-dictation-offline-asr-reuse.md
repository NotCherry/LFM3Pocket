# ADR 0063: Reuse Pinned Offline STT Backends in Dictation Studio (Phase 1.5)

- Status: Accepted (amended by [ADR 0065](0065-parakeet-tdt-v3-multilingual-asr.md) §1: Dictation may also use the optional multilingual Parakeet TDT v3 pack)
- Date: 2026-12-09
- Related: [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0022](0022-background-model-downloads.md), [ADR 0060](0060-optional-tstt-c99-stt.md), [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md)

## Context
[ADR 0062](0062-on-device-dictation-and-speaker-annotation.md) shipped Dictation Studio Phase 1 with `WavWaveformAndSegmentEngine` (16 kHz WAV recording, speech-region segmentation, playback, speaker management, and timeline export) while deferring the optional multi-speaker neural diarization pack (`sherpa-onnx` Parakeet TDT 0.6B v3 + pyannote-3.0 + CAM++) to future PRs.

Meanwhile, Hanami already ships two pinned, SHA-256-verified, 100% offline English STT engines (`tstt` Tiny / Parakeet-110M Accurate from [ADR 0060](0060-optional-tstt-c99-stt.md) and Cactus Whistle from [ADR 0021](0021-optional-cactus-whistle-stt.md)) backed by the [ADR 0022](0022-background-model-downloads.md) background download pipeline. Users opening **Dictation** today had no in-tab way to download an offline ASR model or transcribe recordings into text without waiting for the full diarization pack.

## Decision
1. **Reuse Existing Pinned Offline STT Backends in Dictation Studio (Phase 1.5):**
   - `OfflineSttDictationEngine` plugs into `DictationTranscriptionEngine` and transcribes detected 16 kHz mono PCM16 speech windows (chunked to ≤28 s) using whichever of `tstt` or `Cactus Whistle` is installed and selected for Dictation.
   - Both backends keep their **English-only (`en`) scope** per ADR 0021 §5 and ADR 0060; this ADR does not expand Whistle or `tstt` to multilingual transcription.
   - The `DictationTranscriptionEngine` contract remains open for the future multi-speaker neural diarization pack described in ADR 0062.
2. **Isolated Dictation ASR Preference (Zero Chat Side-Effects):**
   - Dictation Studio stores its preferred offline ASR engine (`AUTO`, `TSTT`, `WHISTLE`) in its own `dictation_prefs` preference store and **never mutates `RuntimePreferences.speechInputMode`**. Chat voice input remains Omni-default per ADR 0060/0021 unless the user explicitly changes it in Settings.
   - Downloading a `tstt` or `Cactus Whistle` model from the Dictation **Offline ASR models** sheet reuses `ModelDownloadManager` (ADR 0022: UIDT/WorkManager, SHA-256 verification, free-space check, metered-network confirmation, cancellation) and displays the NVIDIA NeMo / Parakeet CC-BY-4.0 attribution required by ADR 0060.
3. **Save-First Recording & Cancellable Non-Destructive Transcription:**
   - Stopping a live recording **always persists the WAV file and `MeetingSessionEntity` (`RECORDED`) first** before starting transcription on a dedicated `hanami-dictation-asr` background executor (separate from both `ModelRuntime.worker()` and `hanami-dictation-io`).
   - Transcription is user-cancellable from the UI. Cancellation, STT errors, or empty-speech outcomes **never overwrite** an already-transcribed session and never persist partial cancelled output.
   - Re-transcribing an existing session maps transcribed windows to overlapping existing speaker turns and preserves existing speaker metadata inside an atomic Room `@Transaction`.

## Consequences
- Users can download `tstt` (Tiny ~14 MB or Parakeet-110M Accurate ~117 MB) or `Cactus Whistle` directly from Dictation Studio and transcribe recordings offline today, unlocking local LLM summarization, Agent handoff, and full-text SRT/VTT/Audacity/Markdown/CSV/JSON export.
- Multi-speaker neural diarization and voiceprint embedding extraction still await the ADR 0062 Phase 2 neural pack.
