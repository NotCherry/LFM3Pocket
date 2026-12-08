# ADR 0059 — In-app voice input is tap-to-record

- Status: Accepted (merged in [#398](https://github.com/NotCherry/LFM3Pocket/pull/398), 2026-12-08; partially supersedes [ADR 0006](0006-voice-actions-loop.md) decision 1, the in-app hold-to-talk capture)
- Date: 2026-12-08
- Related: [#398](https://github.com/NotCherry/LFM3Pocket/pull/398), [ADR 0006](0006-voice-actions-loop.md), [ADR 0021](0021-optional-cactus-whistle-stt.md), [ADR 0047](0047-quiet-chat-dock-and-normal-advanced-settings.md), [`DESIGN.md`](../DESIGN.md)

## Context

In-app Chat had two capture gestures on one Voice button. The default LFM3-Omni audio path was hold-to-talk. Optional Cactus Whistle speech-to-text was tap to start and tap to stop. The split was easy to miss. A sustained press is also a poor fit for TalkBack and for people who cannot hold a control.

The hands-free listen loop — a listen window, a Listening status, a TalkBack announcement, and a tap to finish while listening — belongs to launching Hanami as the system assistant and to notification-shade Talk ([ADR 0006](0006-voice-actions-loop.md)). That loop was sharing a gesture with ordinary Chat.

## Decision

In-app Chat uses one tap-to-record flow for every speech backend. One tap on **Voice input** starts a recording. The next tap stops it. The control reads **Voice input** while idle and **Stop recording** while capturing. Optional Cactus Whistle speech-to-text and the default LFM3-Omni audio pass use that same gesture ([ADR 0021](0021-optional-cactus-whistle-stt.md)).

The hands-free listen loop stays only for a system-assistant launch (assistant gesture or voice-interaction session) and for notification-shade Talk. Those entries still show Listening, announce it to TalkBack, and finish on a tap while listening. They are not the in-app Voice button.

In Omni audio mode, a finished recording becomes a pending **Voice recording** chip above the composer, in the same chip family as a photo or a document. The chip can be previewed and removed before send. Send submits it as a normal conversation turn, kept with Chat and History like any other attachment. Whistle still turns the recording into text for the normal text pipeline. The tool consent model is unchanged: a recording does not approve an action ([ADR 0006](0006-voice-actions-loop.md)).

The new user-visible strings for this chip ship in English and Polish.

## Consequences

- One in-app gesture for both backends. There is no longer a different press for Omni than for Whistle.
- A tap is easier than a sustained press with TalkBack and for motor impairments. The in-app button does not depend on holding, or on a separate accessibility toggle.
- An Omni recording is visible, previewable, and removable before it is sent, and it is kept in history with the other attachments on that turn.
- Hands-free Listening status, TalkBack announcements, and tap-to-finish while listening remain on the system assistant and on shade Talk.
- Microphone permission, and the short microphone foreground type during a hands-free listen window, are unchanged. Unload still cancels an in-flight listen ([ADR 0006](0006-voice-actions-loop.md)).

## Alternatives considered

- **Keep hold-to-talk for Omni and tap-to-record for Whistle.** Rejected. Two gestures on one button were the confusion this change removes.
- **Make in-app Chat use the hands-free listen loop.** Rejected. That loop is for assistant entry and shade Talk, where the user is not already composing a turn. Chat attaches a recording the user can review before send.
- **Send an Omni recording as soon as the second tap stops, with no chip.** Rejected. A pending chip matches a photo or a document: the user can preview it, remove it, or add a question before Send.

## References

- [#398](https://github.com/NotCherry/LFM3Pocket/pull/398)
- [ADR 0006](0006-voice-actions-loop.md)
- [`DESIGN.md`](../DESIGN.md) — Voice actions (V1), §6.5 Composer, §6.6 Media chip
