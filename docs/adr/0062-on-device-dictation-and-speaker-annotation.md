# ADR 0062 — On-Device Multi-Speaker Dictation & Speaker Annotation

- Status: Accepted (Phase 2 diarization implemented by [ADR 0066](0066-on-device-neural-speaker-diarization.md); sherpa-onnx follow-up in Consequences replaced by direct ONNX Runtime execution; live captions extended by [ADR 0067](0067-live-streaming-asr-and-diarization.md))
- Date: 2026-12-09
- Related: [ADR 0020](0020-untrusted-local-documents.md), [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0022](0022-background-model-downloads.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md)

## Context

Hanami supports short single-speaker voice actions, but users also need a dedicated offline-first **Dictation** tab for long (15–60 minute) multi-person conversations with audio scrubbing, speaker annotation, local LLM summarization, Agent context handoff, and export to video editors (DaVinci Resolve, Premiere Pro, CapCut) and DAWs (Audacity).

Key constraints:
- **100% on-device privacy:** Audio, speaker embeddings, and transcripts never leave the device.
- **Process-level recording reliability:** On Android 9–16, microphone capture stops delivering audio when backgrounded or screen-locked unless backed by a `microphone` foreground service and decoupled from Composable lifecycles.
- **Database isolation:** Chat history (`HistoryDatabase` v8, `conversations.db`) enforces strict turn write-ahead atomicity; meeting recordings and biometric voiceprints need independent retention and deletion.
- **Biometric voiceprint safety:** Local speaker embeddings are sensitive biometric data and must never be fabricated when neural embeddings are unavailable.

## Decision

1. **Dedicated Module & Database (`meeting_transcripts.db`):**
   - Isolate meeting sessions, speaker turns, session speakers, and optional enrolled voiceprints in a separate Room database (`MeetingTranscriptDatabase`, v1, `exportSchema = true`), keeping `HistoryDatabase` v8 unchanged.
   - Deleting a session deletes its SQLite rows (cascade), its recorded WAV file (`filesDir/dictation/recordings/`), and any exported files (`filesDir/dictation/exports/`).
2. **Process-Scoped Capture & Microphone Foreground Service:**
   - `DictationSessionController` is process-scoped with its own `hanami-dictation-io` executor (strictly isolated from `ModelRuntime.worker()` / `hanami-infer`).
   - Active capture starts non-exported `DictationRecordingService` (`foregroundServiceType="microphone"`) on `HanamiNotifications.MODEL_RUNTIME_CHANNEL_ID` so recordings survive screen lock, rotation, and leaving the Dictation screen.
3. **Phased Pluggable Engine (`DictationTranscriptionEngine`):**
   - Phase 1 ships `WavWaveformAndSegmentEngine` (audio-only speech-region segmentation and waveform extraction) alongside pure-Kotlin `TranscriptAligner`, `SpeakerClusteringEngine` (incremental $O(n^2)$ centroid-linkage AHC), and `TranscriptExporter` (SRT, WebVTT, Audacity Labels, Markdown, CSV, JSON).
   - Sessions without neural ASR text are explicitly marked audio-only (`languageHint = "audio"`); no fake placeholder transcripts are injected into exports or Chat context.
   - A future optional SHA-256-pinned model pack (ADR 0022 UIDT download: Silero VAD v5 + Parakeet TDT 0.6B v3 INT8 + pyannote-segmentation-3.0 + 3D-Speaker CAM++, Apache-2.0/MIT) will plug into `DictationTranscriptionEngine`.
4. **Biometric Voiceprints:**
   - Enrollment requires a real neural centroid embedding (`centroidBlob.size >= 4`) and commits atomically inside a `@Transaction`. Enrollment is disabled in the UI until a real embedding exists.
5. **Trust Boundary & Export Hardening:**
   - Handing off a transcript to Hanami Chat attaches it as a local document via `FileProvider` (`MainActivity.EXTRA_SHARED_DOCUMENTS`), inheriting [ADR 0020](0020-untrusted-local-documents.md) untrusted-document handling and tool confirmation rules.
   - WebVTT escapes `&`, `<`, `>`; CSV neutralizes formula injection (`=`, `+`, `-`, `@`, `\t`, `\r`); export filenames transliterate diacritics and include a session-ID suffix to prevent collisions.
6. **Atlas Speaker Tokens:**
   - Added neutral speaker accents (`speaker1`..`speaker4`) to `AtlasColors` instead of reusing semantic `danger`/`warn` colors.

## Consequences

- Clean separation between chat history and audio/biometric dictation data.
- Safe background recording across screen lock and configuration changes.
- Follow-up PRs will deliver the optional `sherpa-onnx` Parakeet TDT v3 + pyannote + CAM++ model pack downloader and on-device Dimensity 9500s benchmarks.
