# ADR 0059 — In-app voice input is tap-to-record

- Status: Accepted (merged in [#398](https://github.com/NotCherry/LFM3Pocket/pull/398), 2026-12-08; partially supersedes [ADR 0006](0006-voice-actions-loop.md) decision 1, the in-app hold-to-talk capture)
- Date: 2026-12-08
- Related: [#398](https://github.com/NotCherry/LFM3Pocket/pull/398), [ADR 0006](0006-voice-actions-loop.md), [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0047](0047-quiet-chat-dock-and-normal-advanced-settings.md), [`DESIGN.md`](../DESIGN.md)

## Context

In-app Chat used two capture gestures on one Voice button when hands-free voice actions were on. On the default LFM3-Omni path, that button was hold-to-talk. With voice actions off, and always with optional Cactus Whistle speech-to-text, it was already tap to start and tap to stop. The split was easy to miss. A sustained press is also a poor fit for TalkBack and for people who cannot hold a control.

The hands-free listen loop — a listen window, a Listening status, a TalkBack announcement, and a tap to finish while listening — belongs to launching Hanami as the system assistant and to notification-shade Talk ([ADR 0006](0006-voice-actions-loop.md)). When those voice actions were enabled, that loop shared a gesture with ordinary Chat.

## Decision

In-app Chat uses one tap-to-record flow for every speech backend. One tap on **Voice input** starts a recording. The next tap stops it. The control reads **Voice input** while idle and **Stop recording** while capturing. Optional Cactus Whistle speech-to-text and the default LFM3-Omni audio pass use that same gesture ([ADR 0021](0021-optional-cactus-whistle-stt.md)).

The hands-free listen loop is started only by a system-assistant launch (assistant gesture or voice-interaction session) and by notification-shade Talk. Those entries show Listening, announce it to TalkBack, and finish on a tap while listening. If that listen is already active, the in-app Voice input control shows Listening and a tap finishes it. The control does not start a hands-free session by itself.

In Omni audio mode, a finished recording becomes a pending **Voice recording** chip above the composer, in the same chip family as a photo or a document. The chip can be removed before send. Tap previews the clip by handing it to the device's default app for that file. Hanami does not play it inside the app. Send submits the recording as a normal conversation turn. Chat and History keep the local transcript, or an explicit note when transcription was unavailable. The recording file is temporary and is deleted when the turn finishes. It is not kept the way a photo is. Whistle still turns the recording into text for the normal text pipeline. The tool consent model is unchanged: a recording does not approve an action ([ADR 0006](0006-voice-actions-loop.md)).

The new user-visible strings for this chip ship in English and Polish.

## Consequences

- One in-app gesture for both backends. There is no longer a different press for Omni than for Whistle.
- A tap is easier than a sustained press with TalkBack and for motor impairments. The in-app button does not depend on holding, or on a separate accessibility toggle.
- An Omni recording is visible and removable before it is sent. Preview opens the device's default app. Chat and History keep the transcript, not the recording file. The file is deleted when the turn finishes.
- Hands-free Listening status, TalkBack announcements, and tap-to-finish while listening remain on the system assistant and on shade Talk. While one of those listens is active, the in-app Voice input control shows Listening and a tap finishes it.
- Microphone permission, and the short microphone foreground type during a hands-free listen window, are unchanged. Unload still cancels an in-flight listen ([ADR 0006](0006-voice-actions-loop.md)).

## Alternatives considered

- **Keep hold-to-talk for Omni and tap-to-record for Whistle.** Rejected. Two gestures on one button were the confusion this change removes.
- **Make in-app Chat use the hands-free listen loop.** Rejected. That loop is for assistant entry and shade Talk, where the user is not already composing a turn. Chat attaches a recording the user can review before send.
- **Send an Omni recording as soon as the second tap stops, with no chip.** Rejected. A pending chip matches a photo or a document: the user can preview it, remove it, or add a question before Send.

## References

- [#398](https://github.com/NotCherry/LFM3Pocket/pull/398)
- [ADR 0006](0006-voice-actions-loop.md)
- [`DESIGN.md`](../DESIGN.md) — Voice actions (V1), §6.5 Composer, §6.6 Media chip
