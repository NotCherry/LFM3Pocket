# ADR 0067 — Real-Time Live Streaming ASR & Experimental Live 8-Speaker Diarization (Wave 2)

- **Status:** Proposed
- **Date:** 2026-12-10
- **Relates to:** ADR 0022 (Managed Background Downloads), ADR 0062 (On-Device Dictation Studio), ADR 0063 (Offline ASR Reuse), ADR 0065 (Parakeet TDT v3), ADR 0066 (Offline Neural Speaker Diarization)

## Context
Dictation Studio (ADR 0062–0066) captures lossless 16 kHz PCM16 WAV recordings and runs offline transcription (Parakeet TDT v3 / `tstt` / Cactus Whistle) plus offline neural speaker diarization (`pyannote-segmentation-3.0` + `3D-Speaker CAM++`) after recording stops. Users recording long meetings or bilingual Polish/English notes want **real-time scrolling captions while speaking** without compromising lossless audio capture, Chat LLM inference isolation, or post-recording Studio Refine accuracy.

## Decision

### 1. Threading, Non-Blocking Capture, and RAM Floor
- **Lossless-first audio capture:** `DictationAudioRecorder` (`hanami-dictation-rec`) writes directly to the crash-safe 16 kHz PCM16 WAV file and taps raw frames into a per-session lock-free `StreamingAudioRingBuffer` (`64,000` samples = 4.0 s). Consumer stalls never block WAV writes; overflow drops are counted and advance downstream timeline cursors.
- **Dedicated live thread:** `LiveDictationCoordinator` runs on its own `hanami-dictation-live` thread, strictly isolated from `ModelRuntime.worker()` (`hanami-infer`, ADR 0062).
- **RAM floor:** Live streaming requires `>= 5 GB` total device RAM (`ActivityManager.MemoryInfo`) and `!lowMemory`; lower-RAM devices record losslessly and transcribe offline after stopping.
- **Stop/Start race safety:** Each `start()` allocates a fresh `StreamingAudioRingBuffer` and monotonic session token. `running` clears only in the worker's `finally` block so two ~800 MB ONNX session sets can never coexist in memory.

### 2. Shared 128-Bin Log-Mel Front-End & Fixed-Chunk Streaming
- Wave 1 `StreamingHighPassFilter.processInPlace` (80 Hz Butterworth HPF) + `StreamingMelExtractor` (continuous signal-level pre-emphasis `0.97`, 25 ms Hann window, 10 ms hop, `n_fft = 512`, 128 Slaney bins, `log_guard = 2^-24`) runs **once** per 560 ms chunk.
- `NemotronStreamingAsrEngine` buffers incoming mel frames in `FixedMelChunker` so the cache-aware FastConformer encoder always receives exact `chunkMelFrames` (56 frames = 560 ms) slices, including during `THROTTLED` 2× batching and lookahead-padded `flush()`.
- Language conditioning reads `prompt_dictionary` and `auto_prompt_id` strictly from `encoder.int8.onnx` custom metadata (fail-fast on missing keys; never hardcoded).

### 3. Model Provenance, Licensing, and Two-Tier Diarization Strategy
All weights are opt-in, SHA-256-pinned, and downloaded via ADR 0022 (`ModelDownloadManager` / `ModelDownloadJobService`):
1. **Nemotron 3.5 ASR Streaming 0.6B INT8 (~682 MB):**
   - Base weights: `nvidia/nemotron-3.5-asr-streaming-0.6b` (NVIDIA Open Model License / OpenMDW-1.1).
   - Export: `csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11` @ `ab43d895f5985b1bbab8b6eac8607fcdc05343f3` (Apache-2.0 export).
2. **Nemotron-3-Diarization INT8 (~104 MB, Experimental Live Preview):**
   - Base weights: `nvidia/Nemotron-3-Diarization` (OpenMDW-1.1).
   - Export: `joosthel/Nemotron-3-Diarization-ONNX` @ `4a911fc3ca821b76a99fffd5ce5135bd1efca540` (OpenMDW-1.1).
   - **Important caveat & relation to ADR 0066:** The pinned `joosthel` export was exported for 30.4 s chunks with its own `preprocessor_core.onnx`. Using it on 560 ms chunks from `StreamingMelExtractor` with our bounded top-K `SpeakerCacheManager` heuristic is strictly **experimental live-preview speaker attribution** during recording. **ADR 0066 (`pyannote-segmentation-3.0` + `3D-Speaker CAM++`) remains the authoritative offline diarization & 192-dim voiceprint biometric stack** when running **Re-transcribe / Studio Refine**.

### 4. Thermal Governor & Safe Save Fallback (`LIVE_TRANSCRIBED` vs Offline)
- `ThermalThrottleController` governs live execution:
  - `NORMAL`: 560 ms ASR + live diarization.
  - `THROTTLED` (Android `MODERATE`): 2× chunk batching (sliced into exact 56-frame encoder steps), live diarization skipped while advancing its clock via `skipFrames`.
  - `RECORD_ONLY` (Android `SEVERE+`): immediately closes live ONNX sessions, keeps lossless WAV capture running, and surfaces `LiveNotice.THERMAL_PAUSED`.
- **Clean-completion gate:** `DictationSessionController.stopAndSaveRecording` persists `LIVE_TRANSCRIBED` (skipping offline auto-transcription) **only** when `LiveFinalizeResult.isCleanComplete` is true (zero ring drops, zero errors/OOM, no `RECORD_ONLY` abort, clean lookahead `flush()`, no join timeout, and `streamCursorMs` within 2.5 s of WAV duration). In **all** degraded cases, it falls back to `persistAnalyzedWavAndRefresh` + full offline auto-transcription on the untouched archival WAV.

### 5. Incremental `O(N)` UI Alignment
- `LiveCaptionSynchronizer` freezes committed turns (past `1.2 s` lag or ending in `.?!`) into an immutable list and only runs `TranscriptAligner.align` on the small active tail window, keeping CPU `O(1)` per chunk across 60-minute sessions. `DictationScreen` keys `LazyColumn` items by `speakerId + startMs + endMs`.

## Acceptance Criteria (On-Device Validation Before Default-On)
- Streaming end-to-end caption latency `<= 1.0 s` on mid-range ARM64 (Snapdragon 7/8 Gen, Tensor G2+).
- Zero WAV sample loss across 30-minute sustained recording under `MODERATE`/`SEVERE` thermal transitions.
- On-device WER/DER parity benchmark for Polish (`pl-PL`) and English (`en-US`) comparing live Nemotron 3.5 + experimental live diarizer vs. offline Parakeet TDT v3 + ADR 0066 Studio Refine.
