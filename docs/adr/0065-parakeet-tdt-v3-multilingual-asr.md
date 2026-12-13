# ADR 0065 — Offline Polish & 25-Language ASR via Parakeet TDT 0.6B v3 INT8 (ONNX Runtime)

- Status: Accepted (amends [ADR 0063](0063-dictation-offline-asr-reuse.md) §1 to expand Dictation Studio beyond English-only backends; live streaming captions are a separate optional engine in [ADR 0067](0067-live-streaming-asr-and-diarization.md))
- Date: 2026-12-10
- Related: [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0022](0022-background-model-downloads.md), [ADR 0060](0060-optional-tstt-c99-stt.md), [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md), [ADR 0063](0063-dictation-offline-asr-reuse.md)

## Context

Hanami's existing offline STT backends (`tstt` Tiny / Parakeet-110M and Cactus Whistle) are English-only per [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0060](0060-optional-tstt-c99-stt.md), and [ADR 0063](0063-dictation-offline-asr-reuse.md) §1. Users recording or importing Polish (`pl`) and other European-language conversations in Dictation Studio need 100% on-device multilingual transcription with proper diacritics, punctuation, and capitalization.

Hanami already bundles `com.microsoft.onnxruntime:onnxruntime-android:1.23.2` (16 KB ELF aligned for Android 15–17) in `app/build.gradle` for Tiny Voca TTS, enabling ONNX inference with zero additional native `.so` binaries.

## Considered Alternatives

- **Bundle `sherpa-onnx` Android AAR:** Adds a second ~15–25 MB native `.so` stack alongside Hanami's existing ONNX Runtime 1.23.2 AAR, requires separate 16 KB ELF alignment verification, and introduces a second ONNX Runtime binary into the APK.
- **Direct ONNX Runtime execution (chosen):** Reuses Hanami's existing `onnxruntime-android:1.23.2` AAR with pure-Kotlin Slaney mel extraction and TDT greedy decoding, adding zero APK size overhead while remaining compatible with the exact `sherpa-onnx` ONNX export format.

## Decision

1. **Optional Pinned Parakeet TDT 0.6B v3 INT8 Pack (ADR 0022 Managed Download):**
   - Pin `csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8` at commit `ed5d745623472f97cfc2e6c2916ee248798fc5a8` (~670.6 MB total across `encoder.int8.onnx`, `decoder.int8.onnx`, `joiner.int8.onnx`, and `tokens.txt`), each verified by exact byte count and SHA-256 before committing to app-private `filesDir/parakeet-tdt-v3/`.
   - Route downloads through [ADR 0022](0022-background-model-downloads.md) (`ModelDownloadKind.PARAKEET_V3` + `ParakeetTdtV3DownloadTask` via `ModelDownloadManager`: UIDT on API 34+, WorkManager + `dataSync` foreground notification with shade cancellation on API 26–33). Follows ADR 0022 §6 whole-file skip semantics (completed artifacts are skipped on retry; no HTTP Range resume).
   - Require ~750 MB free storage, metered-network confirmation, cooperative cancellation, and confirmed removal from Dictation's **Offline ASR models** sheet.
   - Weights are never bundled in the APK. Future [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md) Phase 2 diarization will reuse the same `filesDir/parakeet-tdt-v3/` files rather than downloading a duplicate ~671 MB copy.
2. **Direct ONNX Runtime Execution (`ParakeetTdtOnnxEngine` + `ParakeetMelSpectrogram`):**
   - Extract 128-bin Slaney log-mel spectrograms (`per_feature` normalized over real audio frames only, 2 s tail silence zeroed after normalization) in pure Kotlin and run encoder/decoder/joiner TDT greedy decoding directly via `ai.onnxruntime.OrtSession` on `hanami-dictation-asr` (never `ModelRuntime.worker()`).
   - Check `ActivityManager.MemoryInfo.lowMemory` before allocating the ~652 MB INT8 encoder, use `OptLevel.BASIC_OPT` to avoid peak graph-fusion RAM spikes, and close sessions in `finally` so native memory is released immediately after transcription.
3. **Dictation-Scoped Preference:**
   - Extend `DictationAsrChoice` with `PARAKEET_V3`. In `AUTO` mode, prefer Parakeet TDT v3 when installed (covering Polish + 24 European languages), falling back to `tstt` or `Cactus Whistle`. Chat's `RuntimePreferences.speechInputMode` remains untouched.
4. **Licensing & Attribution:**
   - NVIDIA `parakeet-tdt-0.6b-v3` weights are licensed under **CC-BY-4.0**; the `k2-fsa/sherpa-onnx` ONNX export is **Apache-2.0**. Full attribution is shown in the Dictation ASR sheet in both English and Polish.

## Consequences

- Full offline Polish (`pl`) and 25-European-language transcription works in Dictation Studio with zero APK size increase.
- Download is large (~671 MB) and strictly opt-in; English-only users can still choose lightweight `tstt` Tiny (~14 MB) or `tstt` Accurate (~117 MB).

