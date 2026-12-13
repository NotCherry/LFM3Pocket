# ADR 0070 — Non-destructive inference-time audio conditioning

- Status: Accepted (implemented in [#413](https://github.com/NotCherry/LFM3Pocket/pull/413))
- Date: 2026-12-10
- Numbering: Decided and implemented in #413 before [ADR 0067](0067-live-streaming-asr-and-diarization.md) took 0067 on `main`. Numbered 0070 after [ADR 0068](0068-local-health-matrix-breadcrumbs-and-watchdog.md) took 0068 and [ADR 0069](0069-opt-in-write-only-telemetry-relay.md) took 0069.
- Related: [ADR 0062](0062-on-device-dictation-and-speaker-annotation.md), [ADR 0063](0063-dictation-offline-asr-reuse.md), [ADR 0064](0064-dictation-external-audio-import.md), [ADR 0065](0065-parakeet-tdt-v3-multilingual-asr.md), [ADR 0066](0066-on-device-neural-speaker-diarization.md)

## Context

Dictation stores each live recording and each imported file as one canonical 16 kHz mono recording ([ADR 0062](0062-on-device-dictation-and-speaker-annotation.md), [ADR 0064](0064-dictation-external-audio-import.md)). Playback, export, and a later transcription all read that file. The file is also the source for speech engines ([ADR 0063](0063-dictation-offline-asr-reuse.md), [ADR 0065](0065-parakeet-tdt-v3-multilingual-asr.md)) and for speaker segmentation and voiceprints ([ADR 0066](0066-on-device-neural-speaker-diarization.md)).

Quiet or distant speech is easy to miss. Low-frequency hum and rumble are easy to treat as speech when the detector uses one fixed loudness gate, which is how [ADR 0066](0066-on-device-neural-speaker-diarization.md) described the energy detector. Some speech engines expect a steadier level and do not normalize their own input. Others already normalize. A voiceprint has to stay comparable with one already enrolled, so the same gain or filter must not be applied to it.

## Decision

1. **In-app front end, nothing extra to ship.** Conditioning is pure application code. It adds no dependency and no download.
2. **The archived recording is the source of truth.** The saved file is never rewritten. Conditioning exists only in memory, at the moment Dictation looks for speech, segments speakers, transcribes, or builds a voiceprint. A later run can use a different front end because the raw file is still there.
3. **Each consumer gets only the conditioning it can tolerate.**
   - Engines that do not normalize their own input (the English tstt and Cactus Whistle engines) get a high-pass, to reduce hum and rumble, and then a level adjustment. Silence is left alone. Quiet speech is lifted. Peaks that the lift would clip are limited smoothly. Speech that is already loud enough is not passed through that limiter.
   - Speaker segmentation and the multilingual Parakeet pack already normalize their input. They get the high-pass only. They do not get gain or other nonlinear processing.
   - Voiceprints are taken from the raw samples. They get neither the high-pass nor the level adjustment, so a new embedding stays comparable with one already enrolled.
4. **Speech regions follow the room, not one fixed gate.** The energy detector estimates a local noise floor and uses hysteresis, so a quiet speaker in a quiet room can still count as speech, and a rise in steady noise during the recording does not. This replaces the fixed peak gate noted in [ADR 0066](0066-on-device-neural-speaker-diarization.md).

## Consequences

- Re-transcription, playback, and export keep using the original recording. A change to the front end does not force every saved session to be re-recorded.
- Quiet speakers are more likely to be transcribed. Steady background noise is less likely to be marked as speech.
- Existing voiceprint enrolments stay compatible, because new embeddings are still made from unprocessed samples.
- The user still hears the raw recording, including rumble the transcript may have ignored. This front end is not a denoiser of the archive.
- Already-loud speech on the leveled path is left as recorded, so a loud take is not softened just because a quiet one would have been lifted.

## Alternatives considered

- **Rewrite the file when it is saved.** Rejected. Playback, export, and every future model would be stuck with one processing choice, and a bad pass could not be undone.
- **Download a neural denoiser.** Rejected for this step. It would add a pack, latency, and another transform that can move voiceprints. A lightweight in-app front end is enough to lift quiet speech and ignore rumble.
- **Run one conditioning path for every model.** Rejected. Leveling helps engines that expect a steadier level, and the same gain would move voiceprints relative to enrolments already stored. Models that normalize internally do not need that gain.
