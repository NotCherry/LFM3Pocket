# ADR 0038 — Large-font docks scroll horizontally instead of stacking

- Status: Accepted (partially superseded by [ADR 0047](0047-quiet-chat-dock-and-normal-advanced-settings.md) — the permanent 5-button dock assumption is obsolete; chat photo/camera/document moved into a collapsible attach tray and Speak reply is contextual, while large-font horizontal scrollable rails remain)
- Date: 2026-11-30
- Related: [#356](https://github.com/NotCherry/LFM3Pocket/pull/356), [#373](https://github.com/NotCherry/LFM3Pocket/pull/373), [ADR 0002](0002-interface-size-density.md), [ADR 0047](0047-quiet-chat-dock-and-normal-advanced-settings.md), [`DESIGN.md`](../DESIGN.md) §6.5 and §11

## Context

Side-by-side chrome stays on one row at a normal phone width and a default font. When `fontScale` is at least 1.3, or the width is under 320dp, those rows stack into a column so wrapped labels stay fully visible ([`DESIGN.md`](../DESIGN.md) §11).

A column is the right trade for a short pair inside a scrolling settings page. It is the wrong trade for a dock that shares the screen with the transcript. The chat media actions are five controls. At a large font they become a tall column, clip, and take the space the conversation needs. A sticky footer with more than one action has the same problem on a compact screen.

[ADR 0002](0002-interface-size-density.md) keeps touch targets at the system 48dp floor while interface size and font scale change. This record leaves that floor, the 1.3 / 320dp threshold, and the density wrap as they are.

## Decision

At `fontScale ≥ 1.3` or width under 320dp, multi-button docks and sticky footers stay a single horizontally scrollable row.

- The chat media actions — photo, camera, document, voice record, and speak — use that row. The user scrolls sideways to reach a control that starts off-screen. Each control sizes to its label, so the label stays on one line and is not ellipsized, and the touch target stays at the 48dp floor. The row does not draw a scrollbar.
- A sticky footer outside the scrolling page uses the same row when it holds more than one action. A footer with a single action stays full width.
- In-page pairs such as import, open, and idle still stack into a column at the same threshold. They live on a scrolling page, so the extra height does not cover the transcript.
- At default font on a typical phone (~360–411dp) the media dock remains two rows.

## Consequences

- Large-font and narrow-width chat keeps a usable transcript. Media actions stay reachable by a horizontal scroll.
- A new dock, or a new sticky footer on a compact viewport, follows this row. A new short pair inside a scrolling settings page may still stack.
- On this row a label stays on one line and is not ellipsized. A control that starts off-screen has no scrollbar to mark it. In-page rows that stack still wrap their labels.
- [ADR 0002](0002-interface-size-density.md) remains the interface-size mechanism. This record covers only the layout of docks and footers once the readable-row threshold is met.

## Alternatives considered

- **Stack the media dock into a column.** This was the previous rule. Rejected. At large font the column overflows a compact screen and hides part of the dock or the transcript.
- **Shrink the controls or ellipsize their labels.** Rejected. Touch targets stay at 48dp, and labels are not ellipsized ([ADR 0002](0002-interface-size-density.md)). On the scrollable row the label stays one line. Stacked in-page rows still wrap.
- **Hide media actions at large font.** Rejected. Photo, camera, document, and voice stay part of the composer.
