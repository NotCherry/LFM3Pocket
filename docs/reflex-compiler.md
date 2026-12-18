# Reflex Compiler

Hanami notices a task you repeat, compiles it into a micro-policy
(10–200 KB), validates it on held-out traces, and shows you the evidence
card: accuracy, risk, size. You install it explicitly or not at all.
The big model wakes only for exceptions.

## Safety contract

- A reflex never executes anything by itself.
- Shadow mode only predicts and records agreement; it proposes nothing.
- An installed reflex proposes through `ToolCoordinator` as a model
  proposal, so Approve/Reject is never bypassed — including for tools
  that would be safe from an explicit user tap.
- A prefix that does not match the compiled pattern is an exception:
  the reflex stays silent and the big model handles it.
- Install requires explicit user acceptance and held-out accuracy
  ≥ 90%. Rollback is always allowed, no questions asked.
- Traces stay on-device. Long text arguments are never pinned as
  constants; varying arguments become slots.

## Pipeline

1. Observe approved tool traces (rejections never teach the reflex).
2. Mine repeated sequences (2–5 steps, support ≥ 3).
3. Align occurrences: constant arguments are pinned, varying ones slot.
4. Validate on held-out occurrences (chronological split).
5. Shadow mode: predict the next step, score agreement.
6. User installs from the evidence card, or rolls back anytime.

## Why

Products sell automations users must design themselves. Hanami compiles
experience: the seventh time you do the same thing, it should be a
reflex, not another round of reasoning. This is the flagship of the
tiny-model program — a phone that learns its user and compiles that
learning into private, offline reflexes.
