# ADR 0066 — On-Device Neural Speaker Diarization (Pyannote 3.0 + 3D-Speaker CAM++ via ONNX Runtime)

- Status: Accepted (implements [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md) Phase 2 diarization)
- Date: 2026-12-10
- Related: [ADR 0022](0022-background-model-downloads.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md), [ADR 0065](0065-parakeet-tdt-v3-multilingual-asr.md)

## Context

[ADR 0065](0065-parakeet-tdt-v3-multilingual-asr.md) added offline Polish and 25-European-language ASR via Parakeet TDT 0.6B v3 INT8, while [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md) already shipped `SpeakerClusteringEngine`, `TranscriptAligner`, and Room voiceprint persistence (`SessionSpeakerEntity.centroidBlob`, `EnrolledSpeakerEntity`). However, without a neural speaker segmentation and voiceprint embedding model, `OfflineSttDictationEngine` fell back to peak-amplitude segmentation (`peak >= 700`) and assigned all transcribed turns to `speaker_1`.

## Decision

1. **Optional SHA-256-Pinned Diarization Pack (~34 MB, ADR 0022 Managed Download):**
   - Pin two ONNX models executed directly on Hanami's already-bundled `onnxruntime-android:1.23.2` (zero extra native `.so` binaries, 16 KB ELF aligned):
     - **Segmentation & Overlap Detection:** `pyannote/segmentation-3.0` (`model.onnx`, `5,992,913` bytes, MIT, `csukuangfj/sherpa-onnx-pyannote-segmentation-3-0` @ `9403a6902bb58e3d5ae8c7e77c3422de279db2e0`). Takes 10 s 16 kHz mono windows `[1, 1, 160000]` and outputs `[1, 589, 7]` powerset frame logits (`∅`, 3 local speakers, 3 pairwise overlaps).
     - **Voiceprint Embedding Extractor:** Alibaba DAMO Academy `3D-Speaker CAM++` (`3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`, `28,281,165` bytes, Apache-2.0, `k2-fsa/sherpa-onnx` release). Takes 80-bin Kaldi log-mel Fbank `[1, T, 80]` (Povey window, DC removal, pre-emphasis `0.97`, global-mean CMN) and outputs language-agnostic `[1, 192]` L2-normalized speaker voiceprints.
   - Manage download via `ModelDownloadKind.SPEAKER_DIARIZATION`, `SpeakerDiarizationDownloadTask`, and `SpeakerDiarizationStore` (`filesDir/diarization-v1/`).
2. **Native Word-Level TDT Timestamps + Sequential Memory Safety:**
   - Extend `ParakeetTdtOnnxEngine` with `decodeTdtGreedyTimed` and `transcribeChunkWithTimestamps` to emit word-level `TimedWord` intervals directly from FastConformer encoder frames (`subsampling_factor * 10 ms`, 80 ms stride) at zero extra inference cost.
   - Run Phase 1 (`PyannoteSegmentationEngine` → `CamPlusSpeakerEmbeddingEngine` → `SpeakerClusteringEngine` + cross-window timeline stitching, ~85 MB peak RAM) strictly **before** opening Phase 2 (`ParakeetTdtOnnxEngine`, ~800 MB RAM) on `hanami-dictation-asr`, closing all diarization `OrtSession`s first.
   - Feed `pyannote` speech regions (instead of naive `peak >= 700` gating) into Phase 2 ASR and align words via `TranscriptAligner.align`. For non-timestamped backends (`tstt`, `Cactus Whistle`), transcribe speaker-pure diarization windows.
3. **Real On-Device Biometrics & Graceful Fallback:**
   - Persist real 192-dim CAM++ cluster centroids to `SessionSpeakerEntity.centroidBlob`, unlocking **Enroll voiceprint** in the Speakers sheet and automatic cross-session speaker recognition via `SpeakerClusteringEngine.matchEnrolledProfiles`.
   - When the ~34 MB diarization pack is not installed, Dictation Studio degrades cleanly to single-speaker ASR mode and displays a non-blocking hint to install the pack.

## Consequences

- Multi-speaker Polish, English, and multilingual recordings separate speakers accurately even across zero-pause turn switches and overlapping speech, with zero APK size increase.
- Voiceprint enrollment and cross-session speaker recognition now work end-to-end on real neural embeddings while keeping all audio and biometrics 100% on-device.
