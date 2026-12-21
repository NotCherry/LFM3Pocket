# Hanami camera chat (Mirage) — release notes draft

> **Draft for Dawid's approval. Not published, not a stable release.**
> Do not copy this into a release until the feature has passed a real
> on-device session (POCO) and Dawid has approved the final wording.
> Version number intentionally left blank.

## Point the camera. Ask about what it sees.

Hanami can now watch through the camera while you talk to it — entirely
on your phone. No frames leave the device, no account, no cloud vision
API quietly reading your desk.

- **It remembers what it saw.** While camera chat is open, Hanami keeps a
  short scene memory: what was on the desk, what the sign said, what
  changed. Ask "what was the total on that receipt?" and it answers from
  what it actually observed, citing the observation — or says it didn't
  see it, instead of inventing a number.
- **Text in the world becomes usable.** Point it at a poster, a receipt,
  a timetable. Hanami reads the text and offers one-tap actions — save a
  note, set a reminder, add a calendar event. Nothing runs on its own:
  every action still lands on the same Approve/Reject card as everything
  else in Hanami, with the text editable before you approve.
- **It notices change.** Objects get stable identities while you watch,
  so Hanami can tell "the mug is still there, the keys just appeared,
  the price changed" apart from a fresh guess every frame.
- **Your words win.** If you're mid-conversation, perception waits.
  Camera work never talks over your turn.
- **It respects the phone.** If the device gets hot, perception slows
  down and then pauses instead of cooking the battery. The preview and
  composer keep working; only the looking pauses.
- **You can make it forget.** Scene memory expires on its own, pinned
  observations are the only ones kept longer, and discarding a session
  deletes what it saw. Pinning is explicit; forgetting is explicit.

## Honest limits

- This needs the optional Mirage vision model downloaded first. Without
  it, camera chat still opens and you can type, but Hanami isn't looking.
- It sees keyframes, not video. Fast motion, blur, and bad light mean
  missed or wrong observations. Object names and read text can be wrong —
  treat numbers, dates, and prices as "check before you trust", which is
  why actions always need your approval.
- Camera chat is foreground-only. Lock the phone or leave the screen and
  perception stops immediately.
- Sustained looking costs battery and heat. The thermal pause is a
  feature, not a bug, but on a hot day you will hit it.
- Scene memory is short and local to the conversation. It is not a
  searchable photo library and it does not sync anywhere.
- Not yet verified as a stable feature: frame rate, latency, and thermal
  behaviour still need a full on-device pass before anyone should call
  this done.

## What this is not

Not surveillance, not a background camera, not cloud vision with a
privacy label on it. The camera runs only while you hold the screen open,
the model runs on the phone, and what it saw expires unless you pin it.
