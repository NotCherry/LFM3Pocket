# ADR 0066 — On-Device Neural Speaker Diarization (Pyannote 3.0 + 3D-Speaker CAM++ via ONNX Runtime)

- Status: Proposed (pending on-device Dimensity 9500s latency/RAM and PL/EN DER benchmarks; speech-region detection amended by [ADR 0068](0068-dictation-nondestructive-audio-conditioning.md): the fixed peak gate is replaced by an adaptive noise floor; experimental live speaker labels extended by [ADR 0067](0067-live-streaming-asr-and-diarization.md), while this record stays authoritative for refine and re-transcribe)
- Date: 2026-12-10
- Related: [ADR 0022](0022-background-model-downloads.md), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md), [ADR 0065](0065-parakeet-tdt-v3-multilingual-asr.md)

## Context

[ADR 0065](0065-parakeet-tdt-v3-multilingual-asr.md) added offline Polish and 25-European-language ASR via Parakeet TDT 0.6B v3 INT8, while [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md) already shipped `SpeakerClusteringEngine`, `TranscriptAligner`, and Room voiceprint persistence (`SessionSpeakerEntity.centroidBlob`, `EnrolledSpeakerEntity`). However, without a neural speaker segmentation and voiceprint embedding model, `OfflineSttDictationEngine` fell back to peak-amplitude segmentation (`peak >= 700`) and assigned all transcribed turns to `speaker_1`.

## Considered Alternatives

1. **Bundle `sherpa-onnx` Android AAR (`OfflineSpeakerDiarization` via JNI):**
   - Pros: Battle-tested C++ pipeline with `kaldi-native-fbank` and fast clustering out of the box.
   - Cons: Ships a second ~15–25 MB native `.so` stack alongside Hanami's already-bundled `com.microsoft.onnxruntime:onnxruntime-android:1.23.2`, requires duplicate 16 KB ELF alignment checks (ADR 0026), and inflates every release APK even for users who never enable Dictation.
2. **Alternative speaker embedders (WeSpeaker ResNet34-LM / ReDimNet2-B3):**
   - WeSpeaker ResNet34-LM (`wespeaker_en_voxceleb_resnet34_LM.onnx`, CC-BY-4.0) and ReDimNet2-B3 (MIT) are strong alternatives; CAM++ (`3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`, Apache-2.0, ~28 MB) was chosen initially for its permissive Apache-2.0 license, small 192-dim output, and well-documented Kaldi 80-bin Fbank metadata (`normalize_samples=1`, `feature_normalize_type=global-mean`).
3. **Stay on energy-VAD / single-speaker mode:**
   - Unacceptable for multi-speaker interviews and meetings where speakers alternate with < 650 ms pauses or overlapping speech.
4. **Direct ONNX Runtime 1.23.2 execution (chosen):**
   - Reuses Hanami's existing 16 KB-aligned `onnxruntime-android:1.23.2` AAR with zero APK size increase, pure-Kotlin Kaldi 80-bin Fbank verified against `kaldi-native-fbank` golden vectors, and SHA-256-pinned opt-in model downloads.

## Decision

1. **Optional SHA-256-Pinned Diarization Pack (~34 MB, ADR 0022 Managed Download):**
   - Pin two ONNX models executed directly on `onnxruntime-android:1.23.2`:
     - **Segmentation & Overlap Detection:** `pyannote/segmentation-3.0` (`model.onnx`, `5,992,913` bytes, MIT, `csukuangfj/sherpa-onnx-pyannote-segmentation-3-0` @ `9403a6902bb58e3d5ae8c7e77c3422de279db2e0`). Takes 10 s 16 kHz mono windows `[1, 1, 160000]` and outputs `[1, 589, 7]` powerset frame logits (`∅`, 3 local speakers, 3 pairwise overlaps), with frame timestamps centered at `f * frameShift + receptiveField / 2` (~31 ms offset).
     - **Voiceprint Embedding Extractor:** Alibaba DAMO Academy `3D-Speaker CAM++` (`3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`, `28,281,165` bytes, Apache-2.0, `k2-fsa/sherpa-onnx` release). Takes 80-bin Kaldi log-mel Fbank `[1, T, 80]` (Povey window, DC removal, pre-emphasis `0.97`, global-mean CMN) and outputs `[1, 192]` L2-normalized speaker embeddings.
   - Manage download via `ModelDownloadKind.SPEAKER_DIARIZATION`, `SpeakerDiarizationDownloadTask`, and `SpeakerDiarizationStore` (`filesDir/diarization-v1/`). SHA-256 digests are verified on download before atomic commit; `isReady()` validates the completion marker, revision pin, and exact byte lengths at runtime.
2. **Bounded Complexity, Sequential RAM Safety & Disjoint ASR Regions:**
   - Run Phase 1 (`PyannoteSegmentationEngine` → `CamPlusSpeakerEmbeddingEngine` → `SpeakerClusteringEngine` + center-weighted deduplicated timeline stitching) strictly **before** opening Phase 2 (`ParakeetTdtOnnxEngine`, ~800 MB RAM) on `hanami-dictation-asr`, closing all diarization `OrtSession`s first and checking `ActivityManager.MemoryInfo.lowMemory`.
   - Cap AHC seeds at `MAX_AHC_SEEDS = 300` (stratified across time, keeping the AHC similarity matrix ≤ 360 KB even on 1–3 hour recordings), assign all remaining window embeddings in $O(N \cdot K)$, and refine centroids over all clean embeddings.
   - Filter AHC clean seeds by **actual clean speech duration** (`effectiveDurationMs`), not span bounding envelopes.
   - Extend `ParakeetTdtOnnxEngine` with `decodeTdtGreedyTimed` and `transcribeChunkWithTimestamps` (80 ms FastConformer stride). Run ASR on the **strictly disjoint union** `pyannoteRegions ∪ energyVadRegions` so quiet/short speech is never dropped and boundary audio is never transcribed twice. For non-timestamped backends (`tstt`, `Cactus Whistle`), build strictly disjoint speaker-pure windows with overlap resolution and gap-clamped padding.
3. **Real On-Device Biometrics, Explicit Error Surface & User-Data Safety:**
   - Persist real 192-dim CAM++ centroids to `SessionSpeakerEntity.centroidBlob`, unlocking **Enroll voiceprint** and cross-session matching (`SpeakerClusteringEngine.matchEnrolledProfiles`).
   - On re-transcription with `replaceSpeakers = true`, carry over non-default user-renamed display names strictly 1:1 (centroid cosine ≥ 0.72 first, then temporal-overlap fallback for legacy `centroidBlob == null` sessions).
   - Never silently swallow `OutOfMemoryError` or runtime failures: log warnings and surface a localized single-speaker fallback notice in the UI.

## Caveats & Pending Benchmarks

- **Polish (`pl`) generalization & threshold calibration:** `3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced` was trained on Chinese and English corpora; acoustic speaker transfer to Polish and the initial `CAM_PLUS_CLUSTER_THRESHOLD = 0.55` default are engineering hypotheses to be empirically validated (DER / speaker confusion) on real PL/EN recordings.
- **On-device profiling:** Peak RSS and wall-clock latency for 10 min and 60 min recordings on target mobile SoCs (e.g., Dimensity 9500s per ADR 0062) remain to be recorded before promoting this ADR from `Proposed` to `Accepted`.
