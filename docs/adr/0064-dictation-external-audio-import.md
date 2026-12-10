# ADR 0064 — Offline External Audio File Import in Dictation Studio

- Status: Accepted
- Date: 2026-12-09
- Related: [ADR 0020](0020-untrusted-local-documents.md), [ADR 0022](0022-background-model-downloads.md), [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md), [ADR 0063](0063-dictation-offline-asr-reuse.md)

## Context

[ADR 0062](0062-on-device-dictation-and-speaker-annotation.md) and [ADR 0063](0063-dictation-offline-asr-reuse.md) shipped live 16 kHz microphone recording and offline ASR transcription in Dictation Studio, but users also need to import existing external audio recordings (voice memos, meeting recordings, podcasts in `.wav`, `.m4a`, `.mp3`, `.ogg`, `.aac`, `.flac`) for offline transcription, speaker annotation, summarization, and export.

External audio files are **untrusted input** (analogous to [ADR 0020](0020-untrusted-local-documents.md)): they can have arbitrary sample rates (8–96 kHz), multi-channel layouts, non-PCM16 decoder output encodings (`ENCODING_PCM_FLOAT`, `ENCODING_PCM_8BIT`), multi-hour durations, or malformed containers that stall OEM decoders.

## Decision

1. **System Codecs + Stateful Anti-Aliased Resampling:**
   - Decode SAF-selected `audio/*` files on `hanami-dictation-io` via Android's built-in `MediaExtractor` + `MediaCodec` (zero new native libraries, `minSdk 26` compatible).
   - Inspect `MediaFormat.KEY_PCM_ENCODING` (API 24+) and explicitly decode `ENCODING_PCM_16BIT`, `ENCODING_PCM_FLOAT`, and `ENCODING_PCM_8BIT` (rejecting unsupported encodings with a clear error).
   - Resample to canonical 16 kHz mono PCM16 WAV via `StreamingPcmResampler` (2nd-order Butterworth low-pass anti-aliasing filter at ~7 kHz when downsampling + stateful fractional phase and previous-sample continuity across decoder buffers to prevent timestamp drift and clicks).
2. **Resource Caps, Free-Space Check & Cancellation:**
   - Cap imported audio at **2 hours** (`MAX_IMPORT_SAMPLES = 16,000 * 7,200`, ~230 MB raw PCM16), notifying the user if truncated.
   - Check `usableSpace` before decoding (consistent with [ADR 0022](0022-background-model-downloads.md)).
   - Support cooperative user cancellation (`AtomicBoolean`) and an idle-iteration decoder watchdog so malformed files cannot hang `hanami-dictation-io`.
3. **Orphan-Free Save-First Persistence:**
   - Share the save-first persistence helper with live recording (`ADR 0063`). If any step fails or is cancelled before `saveSession` commits, delete the imported WAV file so zero orphan audio files remain in `filesDir/dictation/recordings/`.
   - When an offline ASR backend is ready, auto-start transcription on `hanami-dictation-asr` (or notify the user if another transcription is already in progress).

## Consequences

- Users can import standard audio files offline without increasing APK size.
- Accurate 44.1 kHz / 48 kHz → 16 kHz conversion preserves timeline sync for SRT/WebVTT/Audacity exports and ASR accuracy.
