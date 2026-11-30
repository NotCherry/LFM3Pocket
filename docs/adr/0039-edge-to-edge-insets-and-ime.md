# ADR 0039 — Edge-to-edge insets are consumed once, and the media dock yields to the keyboard

- Status: Accepted
- Date: 2026-11-30
- Related: [#356](https://github.com/NotCherry/LFM3Pocket/pull/356), [ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md), [ADR 0038](0038-large-font-docks-scroll-horizontally.md), [`DESIGN.md`](../DESIGN.md) §4 and §6.5

## Context

Hanami targets Android 15 (API 35), where the platform draws edge-to-edge ([ADR 0026](0026-android-12-to-17-compatibility-and-permission-gates.md)). The oldest supported release is API 26. On API 26–34 the window still fits itself inside the system bars unless the app opts out. View screens that pad for system bars opt out on every supported version, so the inset rule below is the same from API 26 through API 35. Those screens add status-bar, navigation-bar, and keyboard insets as padding on the content root.

When the window fits its content inside the system bars and the root pads for those same insets, the padding is applied twice. On a compact screen the composer, including send, falls below the visible area.

The chat media dock is a second consumer of that vertical space. With the on-screen keyboard open, a two-row dock leaves no room for the field and send.

## Decision

### 1. Apply system and keyboard insets once

View screens that pad for system bars draw edge-to-edge on every supported API, including API 26–34 where the platform does not force it. The window leaves its content under the status bar, the navigation bar, and the keyboard. The screen root adds those insets on top of its own content padding, then consumes them so a descendant does not add the same padding again.

### 2. The media dock yields while the keyboard is open

On the chat screen, the media dock is hidden for as long as the on-screen keyboard is visible. The composer and send stay on screen. The dock returns when the keyboard closes. This holds for the two-row dock and for the single scrollable row in [ADR 0038](0038-large-font-docks-scroll-horizontally.md).

Saving inference settings dismisses the keyboard before the chat is shown again, so a recreated screen does not open with the keyboard still covering send. Saving search settings leaves the keyboard as it is.

## Consequences

- A second inset padding on a view that already sits inside this root double-counts the system bars. New View screens that need that padding follow the same once-and-consumed rule.
- Photo, camera, document, and voice actions are unavailable while the user is typing. They return when the keyboard closes.
- Compose screens that pad for system bars on their own are outside this record. The decision is the shared View window path: chat, and the other activities that use it.

## Alternatives considered

- **Fit the window inside the system bars and also pad the root.** Rejected. The two paddings stack and push send off compact screens.
- **Keep the media dock visible above the keyboard.** Rejected. On a small screen the dock and the keyboard together cover send.
- **Leave the keyboard up across an inference-settings save.** Rejected. After the screen is recreated, a leftover keyboard covers send.
