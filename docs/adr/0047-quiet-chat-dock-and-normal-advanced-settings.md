# ADR 0047 — Quiet chat dock, Normal/Advanced Settings modes, and Enhanced Stillwater geometry

- Status: Accepted
- Date: 2026-12-02
- Amended: 2026-12-08 ([#398](https://github.com/NotCherry/LFM3Pocket/pull/398), [ADR 0059](0059-in-app-voice-tap-to-record.md)) — in-app Voice input is tap-to-record, not a hold-to-talk entry
- Related: [#373](https://github.com/NotCherry/LFM3Pocket/pull/373), [ADR 0002](0002-interface-size-density.md), [ADR 0013](0013-atlas-color-tokens-ci-hex-guard.md), [ADR 0024](0024-settings-section-controllers.md), [ADR 0038](0038-large-font-docks-scroll-horizontally.md), [ADR 0039](0039-edge-to-edge-insets-and-ime.md), [`DESIGN.md`](../DESIGN.md), [`UI_E2E_CONTRACT.md`](../UI_E2E_CONTRACT.md)

## Context

As Hanami gained multimodal attachments, document extraction, voice input/output, web search, local workspaces, MCP servers, loopback APIs, and diagnostics, two usability problems emerged:

1. **Chat chrome overload.** The primary chat viewport permanently showed 11 controls at rest (`New chat`, `⋮`, `Compact`, `Clear`, disabled `Stop`, `Send`, plus a two-row five-button media dock for `Photo`, `Camera`, `Document`, `Voice input`, and `Speak reply`). On typical phones this consumed ~42% of vertical screen height and visually bombarded first-time users. [ADR 0038](0038-large-font-docks-scroll-horizontally.md) kept all five media controls in the dock (two rows at default font; one horizontal scrollable row at `fontScale ≥ 1.3` or width < `320dp`).
2. **Settings wall.** `MainActivity` mounted 15 stacked cards (~55 controls) in one flat scroll view with two competing sticky save buttons (`Save` and `Save search`), exposing `ngram-mod`, decode threads, loopback bearer tokens, MCP servers, and LAN diagnostics to newcomers who only wanted to import a model or adjust interface size.
3. **Wireframe austerity.** `0–2dp` corners and equal-weight borders across densely packed controls made Stillwater feel utilitarian rather than calm and crafted.

## Decision

1. **Quiet chat dock and contextual composer (partially supersedes [ADR 0038](0038-large-font-docks-scroll-horizontally.md)).**
   - At rest, the chat utility dock is a **single quiet row** showing **Attach** (`chat_attach_toggle`) and **Voice input** (`voice_record`).
   - **Photo** (`chat_photo`), **Camera** (`chat_camera`), and **Document** (`chat_document`) live inside a collapsible attachment tray (`chat_attach_tray`) that starts `GONE`, expands on tap of `chat_attach_toggle`, and auto-collapses when picking an attachment or when the on-screen keyboard opens ([ADR 0039](0039-edge-to-edge-insets-and-ime.md)). `chat_attach_toggle` updates its visible label (`Attach`/`Hide`), TalkBack `contentDescription`, and `ViewCompat.setStateDescription` (`Expanded`/`Collapsed`).
   - **Speak reply** (`voice_speak`) is strictly contextual: visible only when an assistant reply exists or speech playback is active (`hasSpokenTarget`), never on an empty conversation.
   - Inside the composer, **Compact** (`chat_compact`), **Clear** (`chat_clear`), and **Stop** (`chat_stop`) render only when relevant/active rather than occupying space in an empty or idle state.
   - **Retained from ADR 0038:** at `fontScale ≥ 1.3` or width < `320dp`, both the quiet utility strip and the expanded attachment tray use single horizontally scrollable rows (`StillwaterReadable.addScrollableButtonRail`) so labels never wrap-overflow or clip and touch targets keep the `48dp` floor.

2. **Normal vs. Advanced Settings modes (amends [ADR 0024](0024-settings-section-controllers.md)).**
   - `SettingsModeController` mounts a rounded segmented switcher (`settings_mode_normal` / `settings_mode_advanced`) directly beneath the Settings header and persists the choice in `SharedPreferences` (`settings_mode_advanced`, default `false` → **Normal**).
   - **Normal mode** (`settings_normal_group`, default) contains everyday essentials: Model import/manager, Appearance, Web Search, Local Workspace, Default Assistant, and a footer CTA to open Advanced settings.
   - **Advanced mode** (`settings_advanced_group`) contains power-user and developer controls: Inference & Benchmark, Images, Background & Loopback, Tools/Speech/Integrations, External Tools & MCP, and Diagnostics/Crash Log.
   - **Single contextual Save footer:** `search_save` is shown in Normal mode; `settings_save` is shown in Advanced mode. Because only one save action is visible at a time, the footer stays full width at every font scale.
   - **Deep links:** `showInferenceSettings()` switches to Advanced mode before focusing `settings_context`; `showSearchSettings()` switches to Normal mode before focusing `search_endpoint`.

3. **Enhanced Stillwater architectural geometry and depth (extends [ADR 0013](0013-atlas-color-tokens-ci-hex-guard.md)).**
   - Replace `0–2dp` corners with a unified architectural radius scale shared between Compose (`AtlasShapes`) and View helpers (`StillwaterUi`): `6dp` (`extraSmall`), `8dp` (`small`: chips, badges, code blocks), `12dp` (`medium`: buttons, inputs, reasoning/tool strips), `16dp` (`large`: settings cards, composer, tool confirmation panels, dialogs, segmented tracks), `20dp` (`extraLarge`: pills).
   - Add `borderSubtle` (`#23221F`) strictly for decorative containers and list dividers while keeping interactive text-field boundaries on higher-contrast `borderStrong` / `accent` (WCAG 1.4.11).
   - Apply a viewport-scaled radial candlelight wash (`surfaceGlow` → `surface`) behind the chat viewport so chat matches the Home hero across all densities and interface-size presets ([ADR 0002](0002-interface-size-density.md)).

## Consequences

- Resting chat controls drop from 11 to 4 (`New chat`, `⋮`, `Send`, `Attach`, `Voice input` when empty — 2 utility pills instead of 5 across 2 rows), giving the transcript substantially more vertical reading space.
- Newcomers opening Settings see 5 approachable sections instead of 15 cards, while power users reach every inference, MCP, loopback, and diagnostics control with one tap on `Advanced`.
- Existing Stage 1 IDs remain stable; `UI_E2E_CONTRACT.md` adds `chat_attach_toggle`, `chat_attach_tray`, `settings_mode_normal`, `settings_mode_advanced`, `settings_normal_group`, and `settings_advanced_group`. E2E tests expand `chat_attach_tray` via `chat_attach_toggle` before tapping `chat_photo`/`chat_camera`/`chat_document` and switch Settings modes via the real segmented buttons.
- When `chat_attach_tray` is expanded at `fontScale ≥ 1.3`, two slim horizontal scrollable rows sit stacked briefly until the user taps an attachment or hides the tray.

## Alternatives considered

- **Keep all 5 media buttons permanently visible (status quo from ADR 0038).** Rejected: consumes too much of the primary chat viewport and overwhelms newcomers.
- **Hide `Voice input` inside the Attach tray as well.** Rejected: ~~voice input is a primary hands-free / push-to-talk entry point and~~ keeping it on the single quiet row preserves 1-tap voice access alongside `Attach`. In-app Voice input is tap to start and tap to stop ([ADR 0059](0059-in-app-voice-tap-to-record.md)). Hands-free listen stays on the system assistant and shade Talk.
- **Replace Settings sections with multi-screen drill-down Activities.** Deferred: segmented `Normal | Advanced` grouping delivers immediate cognitive relief while keeping every ADR 0024 section controller and stable test ID intact without a high-risk navigation rewrite.
