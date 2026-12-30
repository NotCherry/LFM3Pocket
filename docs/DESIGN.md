# Hanami — Atlas design system

Binding taste and hard UI rules live in
[`design-standards.md`](design-standards.md) (2026-12-18: zero emoji,
class through removal, typography as the interface, 16dp margin, one
gold action per screen). Where this document and that standard disagree
on spacing or decoration, the standard wins and this document gets fixed
in the same PR.

Authoritative visual and interaction guide for the **Atlas** UI epic (tracker [#135](https://github.com/NotCherry/LFM3Pocket/issues/135) / U00). Implementers of `PocketTheme` (#120 / U03) and screen issues (#126–#131) must follow this document.

The chosen product direction is **Stillwater**: warm-charcoal field, chalk ink, a single candle accent, serif display type, open text blocks, and a top-of-turn collapsible **Reasoning** rail (collapsed by default, with a one-line preview). It does **not** replace Stage 1 AT-01..AT-09 gates; UI acceptance is tracked as UT-01..UT-08 in [`UI_ACCEPTANCE_MATRIX.md`](UI_ACCEPTANCE_MATRIX.md).

---

## 1. Brand and composition rules

| Rule | Requirement |
| --- | --- |
| Brand first | On Home and chat chrome, **Hanami** is the hero wordmark. Liquid AI LFM3 names the models the app runs, not the product. |
| One composition | First viewport reads as one composition, not a dashboard of cards. |
| Hero budget (Home) | Brand + eyebrow + tagline + single quiet status line + primary CTA (or one-tap download card when no model is saved) + starter tasks + optional Reflex candidate card + constant text bottom navigation (**Chat / Tasks / History / Voice / Settings**). No stats strips, schedule chips, or promo clusters ([`design-standards.md`](design-standards.md)). |
| Chat hero | Conversation owns the primary viewport. Model / search / settings are **out** of the first chat viewport (see U10). |
| No hero overlays | No floating badges, promo stickers, or info chips on top of hero media. |
| Cards | Default: **no cards**. Cards only when they wrap a discrete user interaction (e.g. tool Approve/Reject, or the Home model status row in §6.1). If removing border/background does not hurt understanding, do not use a card. |
| One job per section | Each section: one purpose, one headline, usually one short supporting line. |

---

## 2. Color tokens

Use these names in code (`PocketTheme` / `AtlasColors`). Hex values are normative.

| Token | Hex | Role |
| --- | --- | --- |
| `surface` | `#0E0E0C` | App background. Full-bleed. |
| `surfaceRaised` | `#161614` | Slightly lifted panels (tool panel fill, settings groups). |
| `surfaceOverlay` | `#1C1C18` | Modals, consent sheet, overflow menus. |
| `surfaceGlow` | `#1C1A16` | Warm Home radial-gradient highlight (warmer than `surfaceOverlay`). |
| `ink` | `#F3EFE6` | Primary chalk text (body, headlines). |
| `inkSoft` | `#C9C2B4` | Quiet chalk for secondary body (user turns, soft Home copy). Between `ink` and `inkMuted`. |
| `inkMuted` | `#8F897C` | Secondary text, timestamps, hints. |
| `inkDisabled` | `#A39E92` | Disabled controls and placeholders. Light enough for WCAG AA on `surface`. |
| `accent` | `#E6C27A` | Candle: links, primary CTA fill, source links, stream cursor. |
| `accentMuted` | `#8C7340` | Pressed accent, subtle selection. |
| `border` | `#2C2B28` | Hairline borders for tool panels, composer, inputs. |
| `borderSubtle` | `#23221F` | Whisper hairline for decorative containers and list dividers (not interactive input boundaries). |
| `borderStrong` | `#4A473F` | Emphasized borders and unfocused interactive text-field boundaries. |
| `danger` | `#E08A78` | Destructive / Reject. |
| `ok` | `#9DBEA4` | Success / approved tool result. |
| `warn` | `#C4A35A` | Caution / elevated tool risk. |
| `codeBg` | `#0A0A09` | Fenced code / mono blocks. |
| `codeHeaderBg` | `#141411` | Code block / formula header strip. |
| `codeGutter` | `#6B665C` | Non-selectable code line-number gutter. |
| `codeKeyword` | `#E6C27A` | Syntax highlighting keywords (candle gold). |
| `codeString` | `#9DBEA4` | Syntax highlighting string literals (sage). |
| `codeNumber` | `#D9A66B` | Syntax highlighting numeric literals (warm amber). |
| `codeComment` | `#8C8679` | Syntax highlighting comments (warm stone). |
| `codeType` | `#9AB8C9` | Syntax highlighting types, keys, and attributes (cool slate). |
| `codeFunction` | `#D6B4D4` | Syntax highlighting function/method calls (soft plum). |
| `codeAnnotation` | `#E08A78` | Syntax highlighting annotations, macros, and CLI flags (terracotta). |
| `codeDiffAddBg` | `#229DBEA4` | Diff added-line subtle background tint. |
| `codeDiffRemoveBg` | `#24E08A78` | Diff removed-line subtle background tint. |
| `inlineCodeBg` | `#1D1C18` | Inline code span background pill. |
| `quoteBg` | `#131310` | Blockquote, callout, and display math block fill. |
| `tableHeaderBg` | `#1A1916` | Markdown table header bar and column header row fill. |
| `tableStripeBg` | `#121210` | Markdown table alternating row subtle fill. |
| `calloutNote` | `#9AB8C9` | `[!NOTE]` callout accent. |
| `calloutImportant` | `#D6B4D4` | `[!IMPORTANT]` callout accent. |
| `cursor` | `#E6C27A` | Streaming block cursor `▌`. |
| `candleInk` | `#1C1508` | Text on candle fills. |

**Contrast:** Body text (`ink` on `surface`) must remain clearly readable outdoors-ish; do not drop body below chalk on charcoal. Accent is for affordances, not large filled backgrounds behind paragraphs.

**Material3 mapping (U03) & extended tokens:**

| M3 role | Atlas token |
| --- | --- |
| `background` / `surface` | `surface` |
| `surfaceVariant` | `surfaceRaised` |
| `onBackground` / `onSurface` | `ink` |
| `onSurfaceVariant` | `inkMuted` |
| `primary` | `accent` |
| `onPrimary` | `candleInk` (dark ink on candle fill) |
| `tertiary` | `ok` (or semantic accent role) |
| `outline` | `border` |
| `outlineVariant` | `borderSubtle` |
| `error` | `danger` |

Additional Compose-only `AtlasColors` tokens with no direct M3 slot include `surfaceGlow`, `accentMuted`, `borderSubtle`, `borderStrong`, `inkSoft`, `inkDisabled`, `warn`, `ok`, and the code/markdown tokens above. View screens share `StillwaterUi.kt` (allowlisted alongside `AtlasColors.kt`), which also defines pressed-state tokens `CANDLE_PRESSED` (`#D2AE66`) and `PRESSED_FILL` (`#22211D`). Note: `app/src/main/res/values/colors.xml` currently omits 9 Atlas tokens (`surfaceGlow`, `accentMuted`, `border`, `borderSubtle`, `borderStrong`, `danger`, `ok`, `warn`, `codeBg`); View screens read those from `StillwaterUi.kt`.

Atlas epic is **dark-only**; no light ColorScheme required.

---

## 3. Typography

Hanami ships **8 vendored TTF font files** in `app/src/main/res/font/`:
- **Noto Serif Display** (`noto_serif_display_regular.ttf`, `noto_serif_display_bold.ttf`, `noto_serif_display_italic.ttf`) — display, headlines, titles
- **Inter** (`inter_regular.ttf`, `inter_medium.ttf`, `inter_semibold.ttf`) — UI and reading copy
- **JetBrains Mono** (`jetbrains_mono_regular.ttf`, `jetbrains_mono_medium.ttf`) — code, tool names, JSON args, paths, risk codes

Smartphone-first roles defined in `AtlasTypography.kt` (`AtlasTypeRoles`):

| Role | Spec | Use |
| --- | --- | --- |
| `display` | Noto Serif Display regular, `54sp / 56sp`, tracking `-1.0sp` | Home brand / hero product name |
| `headline` | Noto Serif Display regular, `28sp / 34sp`, tracking `-0.3sp` | Screen titles (Settings, History) |
| `title` | Noto Serif Display regular, `20sp / 26sp` | Section titles, turn role labels if shown |
| `body` | Inter regular, **`16sp / 24sp`** | Assistant and user message bodies |
| `bodySmall` | Inter regular, `14sp / 20sp` | Captions, timestamps, rail collapsed hint |
| `label` | Inter semi-bold, `12sp / 16sp`, tracking `0.8sp` | Pills, buttons, settings row labels |
| `mono` | JetBrains Mono regular, `14sp / 20sp` | Tool names, JSON args, paths, fenced code, risk codes |
| `italic` | Noto Serif Display italic, `24sp / 30sp` | Editorial emphasis where used |

**Rules**
- User vs assistant: same `body` size; distinguish by subtle role label or left gutter — **not** by large colored bubbles.
- Markdown headings map into `title` / `headline` scale; do not introduce a third decorative display face in chat.
- Avoid default “AI purple”; keep the vendored serif/sans/mono pairing consistent across Compose and View hosts (`StillwaterUi.kt`).
- Users can raise or lower size via **Settings → Appearance → Interface size**.

---

## 4. Spacing and layout scale

Base unit **4dp**, **8pt grid** with **16dp** screen margin (`AtlasSpacing.kt` & [`design-standards.md`](design-standards.md)):

| Token | dp |
| --- | --- |
| `space1` | 4 |
| `space2` | 8 |
| `space3` | 12 |
| `space4` | 16 |
| `space5` | 20 |
| `space6` | 24 |
| `space8` | 32 |
| `space10` | 40 |
| `space12` | 48 |

**Layout**
- Screen horizontal margin: **`16dp`** phone (`AtlasSpacing.screen`; unified across screens per `design-standards.md`).
- Turn vertical padding: **`12dp`** (`AtlasSpacing.turnY`).
- Composer inner padding: **`12dp`** (`AtlasSpacing.composer`); top bar / chrome control target: **`48dp`** (`AtlasSpacing.chromeControl`).
- Reasoning rail: full-width **top-of-turn collapsible strip** (`ReasoningRail` in `ChatToolTimeline.kt`, mounted in `ChatTurnList.kt`) across all viewports so assistant prose and code blocks keep full reading width.
- Corner radius: **6 / 8 / 12 / 16 / 20dp + `CircleShape` pill** (Stillwater scale shared by `AtlasShapes` and `StillwaterUi`: `6dp` `extraSmall`, `8dp` `small` chips/code blocks, `12dp` `medium` controls/inputs, `16dp` `large` discrete consent panels/composer/dialogs, `20dp` `extraLarge` sheets, and `CircleShape` full pill for primary CTAs such as `About`, `History` `New chat`, and `2A` download prompts — see [`design-standards.md`](design-standards.md)).
- View screens that pad for system bars draw **edge-to-edge** on every supported API (platform-enforced on API 35; opted in on API 26–34). The window leaves content under the status bar, navigation bar, and keyboard. Those insets are applied once on the screen root and then consumed, so a descendant does not add the same padding again ([ADR 0039](adr/0039-edge-to-edge-insets-and-ime.md)).

### 4.1 Interface size (Appearance)

Persisted multiplier **80%–130%** (`InterfaceSize`, SharedPreferences key `interface_scale`). Presets: **Compact** 85%, **Default** 100%, **Large** 115%. Applied app-wide by scaling `densityDpi` in `attachBaseContext` so typography **and** spacing move together **on top of** the system font scale. Compose keeps `minimumInteractiveComponentSize` at a system **48dp** finger target so compact visuals do not shrink touch targets.

---

## 5. Elevation and borders

Atlas prefers **borders over shadows**.

- Default elevation: none (flat charcoal).
- Optional 1dp `border` around composer, tool panel, settings group.
- No multi-layer drop shadows, no glow, no neon accent bloom.
- Dividers: 1dp `border`, full bleed within content column — sparse, not broadsheet hairline grids.

---

## 6. Component recipes

### 6.1 Home desk (`ComposeHostActivity` / `ComposeHostScreens.kt`)

- Full-bleed `surface` desk layout ([`design-standards.md`](design-standards.md)).
- Eyebrow, product name at display scale (`Hanami`), one tagline sentence in `inkSoft`, and a single quiet status line (dot + state text).
- When no model is saved yet, the **borderless 2A pill download prompt** (`RecommendedModelCard`) is the primary action directly on Home rather than a boxy card buried in Settings.
- With a saved model: primary **Continue conversation** / **Open chat** (`open_chat`), secondary **New chat** (`home_new_chat`), **starter tasks**, and a **Reflex candidate card** when a candidate exists.
- Constant text-only bottom navigation bar (`BottomNavigation.kt`): **Chat / Tasks / History / Voice / Settings** with a gold hairline marking the active tab across top-level hosts.
- Preserve E2E tags: `open_chat`, `home_new_chat`, `history_open`, `home_import_model`.

### 6.2 Chat turn (`ChatTurnList` / U08)

- Open text block on `surface` — **not** a Material message bubble card.
- Optional quiet role marker (`YOU` / `Hanami`) in `label` + `inkMuted`. The flat automator transcript still greps `LFM3` (see `UI_E2E_CONTRACT.md`).
- Body via `MarkdownBody` (`ink`).
- Sources: steel-accent text links or compact link row under the answer — not chips stuck on a hero.
- Media: preview chip / thumbnail row under the turn or above composer (see 6.6) — not only `[photo attached]` plain text when a bitmap is available.
- Streaming: append chalk block cursor `▌` to the active assistant body.

### 6.3 Reasoning rail (U08)

- **Placement:** full-width top-of-turn collapsible strip above the assistant answer (`ReasoningRail` in `ChatToolTimeline.kt`, mounted by `ChatTurnList.kt`) across all viewports.
- **Default:** collapsed. Collapsed control shows `Reasoning` (or equivalent) in `bodySmall` with chevron and a single-line plain-text preview. While a trace is still streaming, the collapsed control reads as in progress.
- **Expanded:** mono or `bodySmall` text of cleaned reasoning; `surfaceRaised` + `border`; no purple glow.
- **Level:** Settings → Inference chooses Auto (the default), Off, or Low / Medium / High. Auto lets the model decide whether to think, and a reservation keeps room for the visible answer. The same reservation can shrink the Low, Medium, and High caps below their settings clamp. The saved trace is what History shows in this same rail ([ADR 0034](adr/0034-reasoning-level-and-history.md), [ADR 0061](adr/0061-context-ceiling-128k-and-auto-answer-room.md)).
- Expanding must not steal focus from stream cursor in the answer body.
- Reasoning content is **never** concatenated into the answer body or into the flat E2E answer lines as raw tags (see sanitizer U06).

### 6.4 Tool panel (U11)

- Bordered panel: `surfaceRaised` fill, `borderStrong` stroke, radius **12–16dp** (same as §4 / `AtlasShapes`).
- Header: tool name in `mono` + optional risk tint (`warn` / `danger` / `ok`).
- Body: arguments / details in `mono`, selectable where useful.
- Actions, while a proposal is waiting: **Approve** / **Reject** as clear buttons; keep stable IDs `tool_approve`, `tool_reject`, `tool_details`, `tool_status` (add `tool_risk`, `tool_result` per U11).
- A proposal that cannot proceed because setup or a permission is missing is a resolved outcome. The panel shows the denial reason and **Open Settings** / **Otwórz Ustawienia** (`tool_open_settings`). Approve and Reject stay off that card, and no consent prompt is raised. That includes a missing picked calendar ([ADR 0014](adr/0014-calendar-tools-picked-calendar.md)) and a missing runtime permission ([ADR 0026](adr/0026-android-12-to-17-compatibility-and-permission-gates.md)).
- **Open Settings** opens Hanami Settings when the denial points at setup inside the app, such as a picked calendar, calendar write access, or External Tools. When the denial says the permission is granted in Android app settings, the same control opens the system app page.
- The permission and setup check runs before taint-aware confirmation, so a blocked proposal never executes and shows no confirmation. Every pending tainted side effect still requires that confirmation ([ADR 0025](adr/0025-taint-aware-tool-confirmation.md)).
- The chat transcript and the assistant text always state the actual tool outcome. “Awaiting user approval”, and any prompt to review and approve, appear only while Approve and Reject are on screen.
- This is one of the few justified “card-like” containers because it wraps a consent interaction, or a resolved denial with a path to Settings.

### Voice actions (V1)

Hands-free voice is reserved for a system-assistant launch (assistant gesture or voice-interaction session) and for notification **Talk**. It rides the same model residency and tool consent as shade Approve/Reject. Those entries default to one LFM3-Omni audio pass; tool JSON still arrives only as a model proposal. The listen window shows **Listening…**, announces that state to TalkBack, and a tap finishes the listen. Settings may instead select optional on-device speech-to-text: Cactus Whistle, or tstt. In either case command and confirm transcription run through the text pipeline ([#224](https://github.com/NotCherry/LFM3Pocket/pull/224), [`CACTUS_WHISTLE_STT.md`](CACTUS_WHISTLE_STT.md), [ADR 0021](adr/0021-optional-cactus-whistle-stt.md), [ADR 0060](adr/0060-optional-tstt-c99-stt.md)). Spoken confirm uses the exact action read-back plus a closed tak/nie (yes/no) lexicon. A failed or cancelled confirm pass rejects, even if the partial text contains an approval word. Mic capture is a foreground type only during listen windows, and unload cancels listen and confirmation before the model goes away. Later tools — local reminders ([ADR 0007](adr/0007-voice-reminders-workmanager.md)) and calendar read/write ([ADR 0014](adr/0014-calendar-tools-picked-calendar.md)) — use that same consent. When setup or a permission is missing, that confirm step does not start (§6.4). Details: [ADR 0006](adr/0006-voice-actions-loop.md).

In-app Chat does not start that listen loop. **Voice input** is one tap-to-record flow for both speech backends: tap to start, tap again to stop (§6.5). If a hands-free listen is already active, the same control shows Listening and a tap finishes it. In Omni audio mode a finished recording becomes a pending chip that can be previewed and removed, then sent as a normal turn (§6.6). [ADR 0059](adr/0059-in-app-voice-tap-to-record.md) partially supersedes the in-app hold-to-talk capture in [ADR 0006](adr/0006-voice-actions-loop.md).

### 6.5 Composer (U11)

- Anchored bottom bar on `surfaceRaised` (`16dp` corners) with `border` stroke and high-contrast `borderStrong` / `accent` input boundary.
- Multiline field: chalk caret, `ink` text, placeholder `inkDisabled`.
- Send uses accent; Stop (`chat_stop`), Compact (`chat_compact`, Compose `testTag` inside the composer overflow in `ChatComposer.kt` — not yet registered in `res/values/ids.xml`), and Clear (`chat_clear`) appear contextually only when active or relevant rather than cluttering an idle/empty chat.
- **Attach** (`chat_attach_toggle`) and **Voice input** (`voice_record`) are thin icons inside the composer pill; contextual **Speak reply** (`voice_speak`, visible only when a reply exists or speech is active) is a quiet text action under the last answer. Nothing docks below the pill, and there is no permanent Mode strip above it — one status line carries turn state, web-search mode shows in the chat header (#567). Photo, Camera, and Document live inside a collapsible attachment tray (`chat_attach_tray`) that expands on tap and auto-collapses when picking or opening the keyboard.
- **Voice input** is tap to start and tap to stop. Idle, the label is **Voice input** / **Wejście głosowe**; while capturing, **Stop recording** / **Zatrzymaj nagrywanie**. While a hands-free listen is already active, the same control shows **Listening…** / **Nasłuchiwanie…** and a tap finishes that listen. It does not start one. The recording gesture is the same for optional Cactus Whistle speech-to-text and for LFM3-Omni audio. It is not hold-to-talk ([ADR 0059](adr/0059-in-app-voice-tap-to-record.md)).
- While the on-screen keyboard is visible, that dock is hidden so the field and send stay on screen. It returns when the keyboard closes. Saving inference settings dismisses the keyboard so send is not covered after the screen is recreated. Saving search settings leaves the keyboard as it is ([ADR 0039](adr/0039-edge-to-edge-insets-and-ime.md)).

### 6.6 Media chip

- Small preview thumbnail + remove control (`image_preview`, `image_remove`, etc.).
- Border `border`; no floating sticker overlay on the transcript hero.
- A photo sent with a turn is copied completely into private storage before inference, so Retry after process death can use it. An incomplete copy is discarded and does not replace a previous file ([ADR 0003](adr/0003-turn-write-ahead.md)).
- An attached document uses the same bordered chip family under the user turn: the file name while text is being read, then the name with the excerpt size. Follow-up turns may keep a one-line note of which documents are still in context. The excerpt stays untrusted ([ADR 0020](adr/0020-untrusted-local-documents.md), [ADR 0035](adr/0035-local-workspace-deferred-tools-pdf.md)).
- A finished in-app voice recording, when the speech backend is LFM3-Omni audio, uses that same bordered chip above the composer (`audio_attachment`, remove `audio_remove`). The label is **Voice recording** / **Nagranie głosowe** and may include the length. Tap previews the clip by handing it to the device's default app. Hanami does not play it in-app. **Remove** / **Usuń** discards it before send. Send submits the recording as a normal conversation turn. Chat and History keep the local transcript, or an explicit note when transcription was unavailable. The recording file is temporary and is deleted when the turn finishes. It is not copied into private storage the way a photo is ([ADR 0003](adr/0003-turn-write-ahead.md), [ADR 0059](adr/0059-in-app-voice-tap-to-record.md)).

### 6.7 Settings row (U13)

- Settings UI is built as section controllers behind a **settings section host** (`MainActivitySettingsHost`, [ADR 0024](adr/0024-settings-section-controllers.md)) and organized by **`SettingsModeController`** ([ADR 0047](adr/0047-quiet-chat-dock-and-normal-advanced-settings.md)) into **`Normal`** (everyday essentials: Model, Appearance, Web Search, Local Workspace, Default Assistant) and **`Advanced`** (Inference & Benchmark, Images, Background & Loopback, Tools & Speech, External Tools & MCP, Diagnostics) via a rounded segmented switcher (`settings_mode_normal` / `settings_mode_advanced`), showing a single contextual Save footer button per mode. Progress of the original split is tracked in [#264](https://github.com/NotCherry/LFM3Pocket/issues/264). In this doc, **Settings host** means the on-screen settings panel, not that host contract.
- Group on `surface` with optional section `headline`.
- Row: `label` + control (stepper, switch, field) aligned; `mono` for numeric/endpoint values where appropriate.
- Keep IDs: `search_*`, `import_*`. Context/threads/response length have no settings IDs: sizing is automatic.
- **Models & projectors:** The Model section keeps one library of saved models and multimodal projectors. Each entry is a private app copy or a storage link and shows its size when known. When private copies use storage, the section shows that total. Adding another file leaves earlier entries in place. Removal asks for confirmation. Removing a storage link leaves the original file on the device. Removing an app copy deletes that private copy, and when the size is known the confirmation states how much storage that frees. Each model remembers its projector pairing: auto-matched to the most recently added compatible projector in the shared pool, an explicitly chosen projector, or text only. Removing a projector returns any model that had chosen it to auto-match. Startup is **Pinned default** unless the user chooses **Last loaded**. Pinned default keeps the model that starts on open fixed when another model loads, until the user sets a new default. Removing that model moves the role to the most recently used model still saved. When none remain, nothing starts on open. The first saved model is pinned when none is set. Last loaded follows the last model that loaded successfully, including the model already in memory when that mode is chosen. A model enters the library only after that load succeeds, so a failed load does not become the startup default. The same switcher Home opens is also available from the chat overflow menu as **Switch model**. The section states which model starts on open, with its projector, and which model is loaded in memory ([ADR 0056](adr/0056-model-library-projector-pool-and-startup-default.md)).
- **Model hub & one-tap download (2A Pill & Hairline):** `ModelImportSettingsSection`, `ModelManagerPanel`, `ModelManagerCards`, and `RecommendedModelCard` render directly on `surface` (`#0E0E0C`) with muted `inkMuted` kickers, flat `48dp+` hairline rows (`label` left, `value + ›` right), zero nested boxes, zero 2×2 button grids, and no decorative `★` glyphs. Primary download/resume CTAs use a borderless full-width `CircleShape` candle pill; secondary/destructive actions use quiet `TextButton`s (`dangerTextColors()`). Progress uses a `3dp` rounded bar, human step copy (`Step 1 of 2 · Language model`), and a split byte/ETA row. One-time network & license disclosures live in a quiet bottom hairline footnote (`History` pattern).
- **Speech (optional tiny-voca):** Section `SPEECH` / `MOWA` with English-only checkbox (`settings_tiny_voca_tts`), download/remove pack actions (`settings_tiny_voca_download`, `settings_tiny_voca_remove`), and status line (`settings_tiny_voca_status`). Help text must state that the option is English-only, that a missing pack uses system TTS for English, and that non-English replies keep the Omni voice (ADR 0010).
- **Speech input:** LFM3-Omni audio is the default. Optional Cactus Whistle and optional tstt are separate on-device engines. Recognized text enters the normal text pipeline, and no audio or transcript is uploaded. Labels, status, and help are in English and Polish. The three choices are one in-page row (section 11). tstt weights are not in the install: the user downloads a pinned Tiny or Accurate tier, or selects a local `.tstt` file. The copy stays in app-private storage, apart from the checksum-verified download. Remove deletes that private copy, the same way removing an app copy deletes it ([ADR 0056](adr/0056-model-library-projector-pool-and-startup-default.md)). The pinned tstt tiers are English-only. Settings help is the attribution for those NVIDIA weights ([ADR 0021](adr/0021-optional-cactus-whistle-stt.md), [ADR 0060](adr/0060-optional-tstt-c99-stt.md)).
- **Optional model downloads:** Cactus Whistle and tstt now, and the tiny-voca pack later, are user-initiated background transfers. They continue after the user leaves the app, run one at a time, and show progress in a low-importance notification with Cancel when notification permission is granted; denying `POST_NOTIFICATIONS` does not stop the transfer, only shade progress. The file is checksum-verified before an atomic install. User cancel or hard failure deletes `.partial` and leaves a previously verified model in place; a system interrupt keeps `.partial` and the next attempt downloads from byte zero (no Range resume). Before start, free space is checked. On a metered network (typically mobile data) the user confirms first; without that confirmation nothing is enqueued. A download started on an unmetered network without confirmation stays on unmetered networks and waits if the device switches to a metered one. Selecting or removing that model stays disabled while the download runs ([ADR 0021](adr/0021-optional-cactus-whistle-stt.md), [ADR 0022](adr/0022-background-model-downloads.md), [ADR 0060](adr/0060-optional-tstt-c99-stt.md)).
- **Images:** Preparation is on by default (longest-side cap, optional square crop, JPEG quality). The user’s source file is never rewritten ([ADR 0005](adr/0005-prepare-vision-images.md)).
- **Calendar:** Writes require a calendar the user picked here. There is no silent default. Without that pick, or without write access, the tool panel shows the resolved denial in §6.4 ([ADR 0014](adr/0014-calendar-tools-picked-calendar.md)).
- **Loopback:** Prompt-in from the same phone is off by default, token-gated, and cannot approve a tool ([ADR 0015](adr/0015-loopback-api-local-only.md)).
- **Context:** Automatic since 2026-12-22 — no context/threads/response-token settings. Context is 8192 tokens from 6 GiB RAM up, else 4096; threads come from CPU topology; a response runs until the model finishes, the context fills, or Stop. A phone that cannot allocate the context ends the turn with an out-of-memory message (chat saved, no crash), and a GPU allocation that fails reloads on CPU.
- **Reasoning:** Inference offers Auto, Off, Low, Medium, and High. Auto is the default: the model decides whether to think, and the answer keeps room. The rail in §6.3 shows the trace; the answer body does not ([ADR 0034](adr/0034-reasoning-level-and-history.md), [ADR 0061](adr/0061-context-ceiling-128k-and-auto-answer-room.md)).
- **GPU offload (experimental):** Advanced mode only. The choice is Off (CPU, the default), Vulkan, or Adreno OpenCL. The choice saves on tap and applies the next time a model loads. It stays unchanged while a reply is generating. A saved on/off Vulkan choice is kept: on stays Vulkan, and off stays Off. English and Polish labels and help text are both present. The buttons are an in-page row (section 11). Builds with no GPU backend hide the control. A build with only one GPU backend shows only that choice ([ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md), [ADR 0052](adr/0052-opt-in-adreno-opencl-backend.md)).
- **Web search:** Off until the user enables a provider. SearXNG (self-hosted HTTPS, or loopback HTTP on this phone), Wikipedia (no key), Brave Search, or Tavily. Keys stay in private settings. Chat works with search off ([ADR 0033](adr/0033-opt-in-multi-provider-web-search.md)).
- **Local workspace:** One folder the user picks. Reads may run; creating or editing a note waits for confirmation. The workspace can also create a new file of any type (for example a script, JSON, or CSV) after confirmation, never overwriting an existing file and never into a hidden dot-folder. PDF text is extracted on device ([ADR 0035](adr/0035-local-workspace-deferred-tools-pdf.md), [ADR 0055](adr/0055-workspace-fs-write-and-mcp-tool-promotion.md)).
- **Additional Settings sections & screens (`ADR 0056`–`0074`):**
  - **Quick model switcher & voice capture:** `ModelQuickSwitcherDialog.kt` (switch loaded/startup-default model from Home or chat overflow), `VoiceCaptureDialog.kt` (tap-to-record capture dialog).
  - **Mirage camera chat ([ADR 0071](adr/0071-optional-cactus-mirage-vision.md)):** `CameraChatActivity.kt` with live camera preview, quick chips, talk/freeze/torch/flip controls (`camera_chat_*`).
  - **Dictation Studio ([ADR 0062](adr/0062-on-device-dictation-and-speaker-annotation.md)–[0067](adr/0067-live-streaming-asr-and-diarization.md)):** `dictation/DictationScreen.kt` and `dictation/DictationSheets.kt` (lossless recording, offline ASR reuse/Parakeet TDT v3, external audio import, neural diarization, and proposed live streaming captions).
  - **Language & Reply language:** `LanguageSettingsSection.kt` (`settings_language_*`, `settings_reply_language_*`).
  - **Developer Mode & telemetry relay ([ADR 0068](adr/0068-local-health-matrix-breadcrumbs-and-watchdog.md), [ADR 0069](adr/0069-opt-in-write-only-telemetry-relay.md)):** `DeveloperModeSettingsSection.kt` (OFF by default; explicit opt-in + JSON preview).
  - **Reflexes:** `ReflexSettingsSection.kt` (candidates, consent, and history).
  - **Unified voice pack registry ([ADR 0073](adr/0073-unified-voice-pack-registry-and-modes.md)):** shared `ModelPackRegistry`, RAM pre-flight, and voice mode diagnostics.
  - **One-tap drafters ([ADR 0074](adr/0074-lfm3-dflash2-drafters-and-one-tap-download.md)):** `DFlash2` / `DSpark` compatible draft model downloads (`settings_draft_*`).
- **Contacts, shortcuts, MCP:** Contacts lookup is an opt-in offline read. A custom shortcut is a URI template the user confirms before it opens. An MCP server is optional: loopback works offline, public hosts are HTTPS, and each call waits for confirmation ([ADR 0036](adr/0036-mcp-shortcuts-and-offline-contacts.md)). Cleartext HTTP is allowed only to loopback; private-LAN HTTP is not supported, and a LAN host uses HTTPS ([ADR 0055](adr/0055-workspace-fs-write-and-mcp-tool-promotion.md)). A few enabled MCP or shortcut tools, within a small schema budget, are offered to the model directly; a larger set stays discoverable on demand ([ADR 0055](adr/0055-workspace-fs-write-and-mcp-tool-promotion.md)). The client requests the current protocol release, continues only with a negotiated version in the supported set, and speaks Streamable HTTP only ([ADR 0044](adr/0044-mcp-protocol-version-negotiation.md)).

### 6.8 History list + reader (U12)

- List: charcoal rows, `ink` title, `inkMuted` preview/time — not Material outlined cards stack.
- **Search** (`history_search_input`): offline full-text over saved messages; results use highlighted snippets and open the reader scrolled to the hit. Combining diacritics fold in the index. Polish `ł` does not. A query that contains `l` or `L` also tries a bounded set of `ł` / `Ł` substitutions, including mixed text such as `Łódź lot` ([ADR 0031](adr/0031-history-fts-offline-search.md)).
- **New chat** (`history_new_chat`) starts a new conversation (see 6.11).
- Reader: **same** turn / markdown / reasoning components as live chat for parity (UT-06).

### 6.9 Consent + camera chrome (U14)

- `ToolConfirmationActivity` and camera status surfaces use Atlas tokens (overlay charcoal, chalk text, steel accent primary).
- No CameraX rewrite; status strings remain clear and testable (`camera_status`, etc.).

### 6.10 Status pills

- Offline / search opt-in: compact label + optional accent outline; not a cluster of marketing chips.
- Live generation status (`chat_live_*`): readable chalk on charcoal; do not obscure the transcript. The line names the current stage (load, prefill, or decode) while a reply is running.

### 6.11 Conversation lifecycle

- **Open chat** resumes the last live session.
- **New chat** (Home, History, and the chat top bar) starts a new conversation and a new history entry.
- **Clear** empties the transcript and keeps the same conversation.
- Starting a new chat while a reply is generating asks for confirmation, the same guard as switching conversations from History.
- **Compact** is a separate, user-visible step. It shortens the live prompt with a rolling summary stored on the conversation and restored when that conversation is opened again. The stored transcript stays intact ([ADR 0019](adr/0019-explicit-conversation-compact.md)).
- An attached document is untrusted context. Any pending side-effect tool call proposed after reading untrusted content goes through taint-aware confirmation after permission/setup checks pass ([ADR 0025](adr/0025-taint-aware-tool-confirmation.md), amending [ADR 0020](adr/0020-untrusted-local-documents.md)).
- The chat top-bar **New chat** action (`chat_new_chat`) uses an accent label and meets the Interface size minimum touch target (section 11). TalkBack announces its visible label.
- User-visible strings for these actions, including the default title of an untitled conversation, ship in English and Polish.

---

## 7. Motion

Ship a few intentional motions — presence and hierarchy, not noise.

| Motion | Behavior |
| --- | --- |
| Stream cursor | `▌` blink ~1Hz opacity pulse; stop blinking when generation ends. |
| Reasoning rail | Expand/collapse height + fade ~200–280ms; ease-in-out; default collapsed. |
| Send | Light scale or opacity flash on send affordance (~100–150ms); do not bounce the whole transcript. |
| Screen enter (Home) | Optional short fade/slide-up of CTA group (~250ms). Avoid perpetual background gradients animation. |

**Avoid:** parallax stacks, shimmer skeletons as brand, accent glow pulses, confetti.

---

## 8. Markdown block renderer (U07 rework)

Render with in-house pure-Kotlin parser (`MarkdownParser`, `MarkdownInlineParser`, `CodeSyntaxHighlighter`, `MathFormatter`) and Compose block components (`MarkdownBody`, `MarkdownBlocks`, `MarkdownMathBlock`) — zero Markwon/WebView dependencies:

- Headings (ATX `#`–`######` with subtle rule on H1/H2, Setext `===`/`---`) and horizontal rules (`---`, `***`, `___`, `<hr>`)
- Paragraphs with hard breaks, backslash escapes, HTML entities, bold, italic (word-boundary safe for `snake_case`), bold+italic, strikethrough, underline, highlight, `<kbd>`, `<sup>`/`<sub>`, multi-backtick inline code (no injected literal spaces)
- Nested bullet & ordered lists (preserving `startNumber`), continuation blocks, and GFM task checkboxes (`[ ]`/`[x]`)
- Fenced code blocks (` ``` ` / `~~~`, 3+ fence chars, 0–3 space indent stripped; 4+ spaces stay text) with header bar (normalized language + Wrap/Scroll toggle + one-tap Copy with feedback), horizontal scroll by default, non-selectable line-number gutter (3+ lines), collapse toggle (>30 lines), and offline Stillwater syntax highlighting (plus full-width line-tinted `diff`/`patch`)
- GFM pipe tables with column alignment, escaped pipes, pipes inside inline code, horizontal scroll, alternating row tint, proportional column fill, and Copy-TSV action
- Blockquotes and GitHub/Obsidian callouts (`[!NOTE]`, `[!TIP]`, `[!IMPORTANT]`, `[!WARNING]`, `[!CAUTION]`) with semantic left accent bars
- Native Compose LaTeX math (display `$$...$$`/`\[...\]` with stacked fractions, radicals, scripts, big-op limits, matrices/cases; currency-safe inline `$...$`/`\(...\)`)
- Collapsible `<details><summary>...</summary>...</details>` blocks and footnotes (`[^id]`)
- Balanced-paren links, formatted labels, bare/angle autolinks with strict URL scheme allowlist (`http`/`https`/`mailto`/`tel`), and offline-safe image reference pills
- Zero-jitter streaming (`key(index, blockKey)` + partial-fence tolerance + negative-lookup caches), Reasoning rail (`compact = true`, markdown-stripped preview), and pretty-printed syntax-highlighted JSON in expanded Tool Call rows

On parse failure: show plain text; never crash the turn list.

---

**Trust-boundary parsers.** The Markdown parser, the workspace path jail, strict tool JSON, MCP event payloads, and document chunking must satisfy property-based invariants: no crash on hostile input, a path that stays inside the workspace, bounded parsing, and chunking that never splits a code point or exceeds its limits ([ADR 0032](adr/0032-property-based-tests-for-trust-boundary-parsers.md)).

---

## 9. Content and sanitization (product copy rules)

- Answer body: **no** raw thinking XML/tag markers, Omni template junk, or special token spill.
- Strip/extract at session→UI boundary (U06); park reasoning in the rail field.
- Flat automator transcript on `chat_transcript` keeps `YOU` / `LFM3` / `▌` semantics for E2E (see [`UI_E2E_CONTRACT.md`](UI_E2E_CONTRACT.md)).
- Sources and tool results stay human-readable; tool JSON stays mono inside the panel.

---

## 10. Anti-patterns (explicit bans)

Do **not**:

1. Purple-on-white or purple-to-indigo “AI” gradients; Material default purple primary.
2. Warm cream (`~#F4F1EA`) + terracotta + high-contrast serif broadsheet look.
3. Neon glow, multi-layer shadows, glassmorphism stacks.
4. Rounded-full pill clusters and marketing chip rows in the hero.
5. Large inset hero image cards or tiled collages on Home.
6. Message bubbles that dominate with colored fills (open text blocks instead).
7. Showing raw thinking / special tokens in the answer body or as the only transcript.
8. Removing or renaming existing Stage 1 test IDs to “look cleaner.”
9. Claiming AT-01..AT-09 **VERIFIED** from Atlas screenshots alone.
10. Dashboard-of-cards Home or chat-first-viewport config strip reclaiming ~⅓ height (U10 removes that). §6.1 allows one model status row on Home.

---

## 11. Accessibility, font scale, and i18n

Stillwater chrome must stay readable when the user enlarges text or display size, and when copy is longer (Polish). Prefer wrapping and flexible heights over shrinking text.

| Rule | Detail |
| --- | --- |
| Text size unit | Use **sp** for readable copy (View `setTextSize` / Compose `.sp`). Never size body or labels in **dp**. |
| Control height | Prefer `WRAP_CONTENT` with a **`minHeight`** floor. Do not hard-code fixed `dp` heights on buttons that can wrap. |
| Side-by-side rows | Keep import / open / idle / Settings mode switcher / Speech input / GPU offload and other in-page rows **horizontal** on typical phone widths (~360–411dp) at default font. Stack those rows to a column when `fontScale ≥ 1.3` or width &lt; **320dp**. |
| Docks and footers | At that same threshold (`fontScale ≥ 1.3` or width &lt; `320dp`), multi-button chat docks use **horizontally scrollable rows** (`addScrollableButtonRail`) so labels stay one line without ellipsizing and the transcript keeps its height. At rest on every font scale, the chat dock is a single quiet row (**Attach**, **Voice input**, plus contextual **Speak reply** once a reply exists); **Photo**, **Camera**, and **Document** expand on demand in a collapsible tray above it (auto-collapsing on pick or IME open). Settings shows a single full-width Save button per mode ([ADR 0038](adr/0038-large-font-docks-scroll-horizontally.md), [ADR 0047](adr/0047-quiet-chat-dock-and-normal-advanced-settings.md)). |
| Truncation | Do not ellipsize chrome labels (buttons, section titles). Dynamic previews (history snippets, long paths) may use bounded `maxLines` + ellipsis. |
| Locales | Ship **English** (`values/`), **Polish** (`values-pl/`), **Spanish** (`values-es/`), **Brazilian Portuguese** (`values-pt-rBR/`) and **German** (`values-de/`) for user-visible chrome. A new locale reaches nightly first and stable only after its on-device model gate passes. Translated strings are often longer — layouts must wrap, not clip. Brand `app_name` stays `translatable="false"`. |
| Interface size | Compact / Default / Large (or 80–130% slider) must not reintroduce clipping. Keep wrapping + `minHeight` (`StillwaterReadable`). |
| New Activity | Every Activity **must** call `InterfaceSize.wrap` from `attachBaseContext` and `InterfaceSize.recreateIfChanged` from `onResume` with the scale captured at attach (see [`docs/adr/0002-interface-size-density.md`](adr/0002-interface-size-density.md)). |
| Touch targets | Visual chrome may be denser; interactive hit areas stay ≥ **48dp** (Compose `minimumInteractiveComponentSize`, View `InterfaceSize.minTouchPx` using system density). |
| Tests | Emulator coverage: fontScale `0.85`–`2.0`, every shipped locale, density variants, **and each interface-size preset** (`TextReadableAtScaleE2eTest`, `ComposeTextReadableTest`). Assert text is fully visible after layout, not only `assertIsDisplayed`. |

---

## 12. Implementation checklist (for PR authors)

- [ ] Colors come from Atlas tokens / `PocketTheme`, not one-off hex in composables (except this doc’s source of truth). Stage 1 CI partially enforces this ([ADR 0013](adr/0013-atlas-color-tokens-ci-hex-guard.md): 8-digit literals, soft chalk, `StillwaterUi` JVM pin — not the full spec ↔ palette matrix).
- [ ] New interactive chrome either reuses a recipe above or extends DESIGN.md in the same PR.
- [ ] E2E IDs preserved; flat transcript contract intact.
- [ ] UT row(s) noted in PR; matrix updated when evidence lands.
- [ ] Screenshots (if any) are U16 device-visual notes and do not flip AT rows.
- [ ] Font-scale / narrow-width / PL chrome still readable (section 11).

---

## 13. Inference performance (concept)

Atlas UI does not surface decode algorithms; inference lives on the Settings host. The context
window runs from 512 to 131072 tokens in steps of 256, and the default stays 4096. A larger window
uses more KV memory; a failed allocation is reported, and a GPU context that cannot be allocated
reloads on CPU. Prefill batch size and the speculative history bound are unchanged
([ADR 0061](adr/0061-context-ceiling-128k-and-auto-answer-room.md)). Besides text KV
reuse and the CPU thread policy ([ADR 0001](adr/0001-arm64-dotprod-and-kv-residency.md)), speculative decoding
is lossless: every drafted token is verified by the target model. It stays opt-in and off by default
([ADR 0054](adr/0054-stacked-lossless-speculative-decoding.md), [ADR 0074](adr/0074-lfm3-dflash2-drafters-and-one-tap-download.md); `AdaptiveSuffixDrafter` and optional `DFlash2`/`DSpark` drafters replace `ngram-mod` from [ADR 0011](adr/0011-ngram-mod-prompt-lookup.md)).
The default drafter is a small in-memory multi-length suffix matcher over the current conversation:
no extra download, its history is cleared on a conversation switch, and it backs off when it stops
paying. Users on higher-RAM devices may optionally import a separate compatible draft GGUF, validated
for vocabulary and architecture compatibility before it is stored. That model runs stacked behind the
suffix drafter and backs off when acceptance drops. It is never bundled, and it is not recommended on
4 GB phones. Drafting runs only on turns eligible for speculation. An explicit reasoning budget
(Low, Medium, or High), a multimodal turn, or a non-literal grammar constraint stays sequential.
Auto may draft, and hands off to sequential decoding when the model opens a think block, so the
answer reservation still applies ([ADR 0061](adr/0061-context-ceiling-128k-and-auto-answer-room.md)).
If hybrid memory cannot trim the prompt tail that lookup needs, that turn decodes sequentially.

CPU-only inference uses the context's own persistent threadpool, with no explicitly listed CPU device.
How many cores that pool uses follows the phone's CPU topology
([ADR 0001](adr/0001-arm64-dotprod-and-kv-residency.md) §4,
[#374](https://github.com/NotCherry/LFM3Pocket/pull/374)). Hanami tells performance cores from
efficiency cores and pins inference to the fastest cores. On a phone whose efficiency cores are
identified, prefill and decode stay on the performance cores, so a slow core does not stall the step
and those efficiency cores stay free for the system. When those cores are not identified, prefill
keeps the headroom rule used on an all-performance phone. On a phone whose cores are all performance
cores, prefill leaves cores free for the Android UI and decode uses the fastest of them. A one-thread
setting stays one thread for both phases. The multimodal projector keeps the 80% / max-6 UI-headroom
rule ([ADR 0001](adr/0001-arm64-dotprod-and-kv-residency.md) §4).

Opt-in GPU backends
([ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md), [ADR 0052](adr/0052-opt-in-adreno-opencl-backend.md))
may also host the draft model, with CPU fallback. The built-in speed test reports sequential and
speculative tok/s, and separates prompt processing with and without a draft model. Measured results
are in [`PERF_ARM64.md`](PERF_ARM64.md).

Each versioned release publishes four arm64 APK targets from one signing identity
([ADR 0053](adr/0053-targeted-arm64-release-apks.md), [`RELEASING.md`](RELEASING.md)).
The universal default carries all CPU variants and both opt-in GPU plugins. A lean universal
carries the same CPU variants and no GPU plugins. A flagship build carries the ARMv8.6 variant
and both GPU plugins. A midrange build carries the ARMv8.2 variant and no GPU plugins. Targeted
builds always keep the ARMv8.0 baseline CPU variant, so a wrongly chosen APK degrades to slower
CPU inference rather than failing to load. CPU-only targets hide the GPU control. The release is
fail-closed: every target must pass verification before that version is published. Asset names
are a stable public contract for sideload updaters.

Phone arm64 builds select one CPU backend at runtime from the variants packaged in that APK and the
device's CPU features. Hanami does not ship separate ARMv9.2 variants: SME and SME2 kernels are
selected at runtime by KleidiAI inside `android_armv8.6_1`. A dedicated SVE2 variant slowed prefill
on 128-bit mobile CPUs ([ADR 0048](adr/0048-dynamic-arm64-cpu-variants.md)). KleidiAI micro-kernels
are chosen at runtime from DOTPROD, I8MM, and, on newer CPUs, SME or SME2, and stay inactive on ARMv8.0 CPUs
([ADR 0049](adr/0049-offline-arm-kleidiai.md)). Base SME without SME2 covers only `Q8_0`/`F32`
(`Q4_K`/`Q4_0` need SME2). On-device SME gain has not been measured. On Android, an unreadable
`smidr_el1` falls back to an SME thread cap of 1, and `GGML_KLEIDIAI_SME=0` is the kill switch
([ADR 0050](adr/0050-ndk-r29-and-llamacpp-b12927-toolchain.md)). Settings → Diagnostics shows the
selected CPU variant, the KleidiAI status, and the SME/SME2 hardware capability. `kleidiai=` reports
DOTPROD or I8MM, or that KleidiAI is off or inactive; `hw_sme=` reports hardware SME/SME2 capability,
not whether SME kernels are running. ADR 0050 records the current toolchain decision:
Android NDK r29, and llama.cpp `b12927` pinned by commit. Native dependencies are pinned and fetched
before the build (llama.cpp by commit, KleidiAI by release tag and checksum, the optional Cactus
runtime as a checksum-verified prebuilt, and the optional tstt C99 engine by release tag and checksum),
so CMake configure needs no network access. Apache-2.0
notices for KleidiAI and Cactus ship in the app. When the tstt source is present it is compiled into
the existing native library, and the MIT engine notice ships in the APK with it (`licenses/tstt/`).
Phone ARM64 release and CI require that source, and a build without it
still compiles with that backend unavailable ([ADR 0060](adr/0060-optional-tstt-c99-stt.md)).

Where a phone arm64 build includes GPU support, it ships two experimental GPU backends as separately
loaded plugins, next to the CPU variants: Vulkan, and Qualcomm Adreno OpenCL. GPU offload is off by
default. In Advanced Settings the user chooses Off (CPU), Vulkan, or Adreno OpenCL, and the choice
takes effect the next time a model loads. Each model load binds only the selected backend, including
after a switch in the same session.
With Off selected, no GPU plugin or vendor driver is opened. Hanami opens a GPU plugin only for the
backend selected for that load.

Vulkan requires Android 10+ (API 29). Hanami probes the device for Vulkan 1.1 first. If that probe
fails, Hanami stays on the CPU until the app is started again. If the Vulkan load fails, or the device
runs out of memory, that load falls back to CPU-only. Arm Mali and Immortalis GPUs with small shared
memory have cooperative matrix disabled automatically
([ADR 0051](adr/0051-opt-in-vulkan-gpu-backend.md)).

Adreno OpenCL runs only on recent verified Qualcomm Adreno GPUs (750, 810, 830, 840, and 850) that
expose the vendor OpenCL library and OpenCL 3.0 with FP16 and the subgroup features the open-source
kernels need. Older Adreno GPUs and other vendors (Mali, Immortalis, Xclipse, Tensor) stay on the CPU,
and the OpenCL plugin stays unloaded. If that check fails, or the plugin cannot be loaded, Hanami stays on the
CPU until the app is started again. If the model load fails, or the device runs out of memory, that
load falls back to CPU-only. Compiled kernels are cached in the app's private cache and stay on the
device. Hanami declares the vendor OpenCL library as optional, so the app still installs on every
phone. Only open-source kernels ship. Qualcomm's proprietary binary kernels stay disabled. The OpenCL
headers and the build-time loader are pinned by release tag and checksum, and the loader stays out of
the app package ([ADR 0052](adr/0052-opt-in-adreno-opencl-backend.md)).

The multimodal projector stays on the CPU. Emulator builds and default F-Droid builds include neither
GPU plugin, and the control is hidden there. No performance claim is made until Vulkan and Adreno
OpenCL are measured on a device.

After a model reports ready, Hanami may prefill the static tool-mode system prefix into the KV cache in the
background and save the system-prompt checkpoint ([ADR 0045](adr/0045-background-system-prompt-kv-prewarm.md)).
The warm-up waits briefly and runs only when the device has memory headroom, is not reporting low memory,
has not just trimmed the session, and web search or a workspace is on. It leaves the UI ready, speeds a
first tool-mode turn that still uses that prefix, and is dropped if the user sends a prompt, inference
settings change, the session is trimmed, or the model unloads.

**Agent tool loop.** A short standalone greeting, thanks, or farewell in English or Polish (excluding
affirmative or negative replies such as `yes`, `tak`, or `ok`), with no attached document or media
(excluding voice recordings already consumed by ASR), stays on the plain chat path while that
conversation has not already entered the tool loop: no tools, no web search, and no injected context
line. Turns with an attached document, photo, or unconsumed recording stay on normal tool-mode
routing so taint-aware confirmation ([ADR 0025](adr/0025-taint-aware-tool-confirmation.md)) is never
bypassed in favor of an unguarded pre-turn search. The tool prompt keeps purpose hints and the
guidance that says when a tool is the wrong choice, including greetings and that context line. Each
turn caps repeated auto-executed calls and web search; past that cap the loop ends with a plain-text
answer. Inside a turn, each tool step keeps the raw assistant text, including reasoning, within a
per-step and per-turn budget so concise tool steps extend the cached prompt prefix while long
reasoning chains fall back to cleaned markup instead of overflowing context
([ADR 0046](adr/0046-bounded-tool-loop-and-greeting-bypass.md)).

## 14. References

| Doc / issue | Role |
| --- | --- |
| Tracker [#135](https://github.com/NotCherry/LFM3Pocket/issues/135) | U00 master checklist |
| [#118](https://github.com/NotCherry/LFM3Pocket/issues/118) | U01 this style guide |
| [#120](https://github.com/NotCherry/LFM3Pocket/issues/120) | U03 `PocketTheme` |
| [`UI_ACCEPTANCE_MATRIX.md`](UI_ACCEPTANCE_MATRIX.md) | UT-01..UT-08 |
| [`UI_E2E_CONTRACT.md`](UI_E2E_CONTRACT.md) | Flat transcript + ID contract |
| [`ACCEPTANCE_MATRIX.md`](ACCEPTANCE_MATRIX.md) | Stage 1 AT-01..AT-09 (unchanged authority for product capability) |
| [`design-standards.md`](design-standards.md) | Binding taste & hard UI rules (2026-12-18) |
| [`StillwaterUi.kt`](../app/src/main/java/com/notcherry/lfm3pocket/StillwaterUi.kt) | Allowlisted View-layer Stillwater tokens, insets, and chrome helpers |
| [`adr/archive/0012-two-tier-emulator-e2e-gating.md`](adr/archive/0012-two-tier-emulator-e2e-gating.md) | Archived emulator two-tier contract; live inventory/`EXCLUDED_CLASSES` clause moved to [ADR 0040](adr/0040-full-inventory-emulator-gate-before-merge.md) |
| [`adr/0040-full-inventory-emulator-gate-before-merge.md`](adr/0040-full-inventory-emulator-gate-before-merge.md) | Full-inventory emulator gate on pull requests and the merge queue |
| [`adr/0041-nightly-api-35-smoke-and-ci-blocker.md`](adr/0041-nightly-api-35-smoke-and-ci-blocker.md) | Nightly API 35 smoke and a standing CI-blocker issue |
| [`adr/0042-agent-invariants-live-in-agents-md.md`](adr/0042-agent-invariants-live-in-agents-md.md) | Agent invariants in `AGENTS.md` stay consistent with this document |
| [`adr/0001-arm64-dotprod-and-kv-residency.md`](adr/0001-arm64-dotprod-and-kv-residency.md) | Text KV residency and SoC-aware CPU threads (§1–§2 static ISA gate superseded by [ADR 0048](adr/0048-dynamic-arm64-cpu-variants.md)) |
| [`adr/0045-background-system-prompt-kv-prewarm.md`](adr/0045-background-system-prompt-kv-prewarm.md) | Background system-prompt KV pre-warm after model load |
| [`adr/0046-bounded-tool-loop-and-greeting-bypass.md`](adr/0046-bounded-tool-loop-and-greeting-bypass.md) | Greeting bypass, descriptive tool prompt, per-turn tool budget, budgeted in-turn KV extension |
| [`adr/0013-atlas-color-tokens-ci-hex-guard.md`](adr/0013-atlas-color-tokens-ci-hex-guard.md) | Normative Atlas color tokens and the CI hex guard |
| [`adr/README.md`](adr/README.md) | ADR index (including unused numbers 0008 and 0009) |
| [`adr/0003-turn-write-ahead.md`](adr/0003-turn-write-ahead.md) | Write the turn before inference; durable photo copy |
| [`adr/0005-prepare-vision-images.md`](adr/0005-prepare-vision-images.md) | Prepare vision images before the projector |
| [`adr/0022-background-model-downloads.md`](adr/0022-background-model-downloads.md) | Background downloads for optional pinned models |
| [`adr/0024-settings-section-controllers.md`](adr/0024-settings-section-controllers.md) | Settings sections behind a settings section host |
| [`adr/0033-opt-in-multi-provider-web-search.md`](adr/0033-opt-in-multi-provider-web-search.md) | Opt-in web search providers |
| [`adr/0034-reasoning-level-and-history.md`](adr/0034-reasoning-level-and-history.md) | Reasoning level and saved traces (decisions 1 and 3 amended by [ADR 0061](adr/0061-context-ceiling-128k-and-auto-answer-room.md): Auto and the explicit caps keep room for the answer) |
| [`adr/0035-local-workspace-deferred-tools-pdf.md`](adr/0035-local-workspace-deferred-tools-pdf.md) | Local workspace, deferred tools, PDF text (amended by [ADR 0046](adr/0046-bounded-tool-loop-and-greeting-bypass.md) and [ADR 0055](adr/0055-workspace-fs-write-and-mcp-tool-promotion.md)) |
| [`adr/0036-mcp-shortcuts-and-offline-contacts.md`](adr/0036-mcp-shortcuts-and-offline-contacts.md) | MCP client, shortcuts, offline contacts (amended by [ADR 0044](adr/0044-mcp-protocol-version-negotiation.md) and [ADR 0055](adr/0055-workspace-fs-write-and-mcp-tool-promotion.md)) |
| [`adr/0044-mcp-protocol-version-negotiation.md`](adr/0044-mcp-protocol-version-negotiation.md) | MCP protocol version negotiation and Streamable HTTP only |
| [`adr/0038-large-font-docks-scroll-horizontally.md`](adr/0038-large-font-docks-scroll-horizontally.md) | Large-font docks scroll horizontally (partially superseded by [ADR 0047](adr/0047-quiet-chat-dock-and-normal-advanced-settings.md)) |
| [`adr/0039-edge-to-edge-insets-and-ime.md`](adr/0039-edge-to-edge-insets-and-ime.md) | Edge-to-edge insets, and the media dock while the keyboard is open |
| [`adr/0047-quiet-chat-dock-and-normal-advanced-settings.md`](adr/0047-quiet-chat-dock-and-normal-advanced-settings.md) | Quiet chat dock, Normal/Advanced Settings modes, and Enhanced Stillwater geometry |
| [`adr/0048-dynamic-arm64-cpu-variants.md`](adr/0048-dynamic-arm64-cpu-variants.md) | Dynamic ARM64 CPU backend variants, selected at runtime (amended by [ADR 0053](adr/0053-targeted-arm64-release-apks.md)) |
| [`adr/0049-offline-arm-kleidiai.md`](adr/0049-offline-arm-kleidiai.md) | Offline-vendored Arm KleidiAI micro-kernels |
| [`adr/0050-ndk-r29-and-llamacpp-b12927-toolchain.md`](adr/0050-ndk-r29-and-llamacpp-b12927-toolchain.md) | Android NDK r29 and llama.cpp b12927 toolchain |
| [`adr/0051-opt-in-vulkan-gpu-backend.md`](adr/0051-opt-in-vulkan-gpu-backend.md) | Opt-in Vulkan GPU backend, loaded only when Vulkan is selected (the settings choice is amended by [ADR 0052](adr/0052-opt-in-adreno-opencl-backend.md)) |
| [`adr/0052-opt-in-adreno-opencl-backend.md`](adr/0052-opt-in-adreno-opencl-backend.md) | Opt-in Qualcomm Adreno OpenCL backend, loaded only when that choice is selected on a verified Adreno GPU |
| [`adr/0053-targeted-arm64-release-apks.md`](adr/0053-targeted-arm64-release-apks.md) | Four arm64 release APKs from one signing identity, with an ARMv8.0 baseline CPU fallback |
| [`adr/0054-stacked-lossless-speculative-decoding.md`](adr/0054-stacked-lossless-speculative-decoding.md) | Stacked lossless speculative decoding: in-memory suffix drafter and an opt-in draft model (amends [ADR 0011](adr/0011-ngram-mod-prompt-lookup.md)) |
| [`adr/0055-workspace-fs-write-and-mcp-tool-promotion.md`](adr/0055-workspace-fs-write-and-mcp-tool-promotion.md) | Confirmed creation of any new workspace file, bounded direct MCP tool promotion, and loopback-only cleartext HTTP (amends [ADR 0035](adr/0035-local-workspace-deferred-tools-pdf.md) and [ADR 0036](adr/0036-mcp-shortcuts-and-offline-contacts.md), including the private-LAN HTTP opt-in) |
| [`adr/0056-model-library-projector-pool-and-startup-default.md`](adr/0056-model-library-projector-pool-and-startup-default.md) | One library of saved models and projectors, per-model projector pairing, and a pinned or last-loaded startup default |
| [`adr/0057-deterministic-invariant-audit-no-ai-pr-review.md`](adr/0057-deterministic-invariant-audit-no-ai-pr-review.md) | Deterministic invariant audit; no AI pull-request review |
| [`adr/0058-storage-linked-models-read-via-open-saf-descriptors.md`](adr/0058-storage-linked-models-read-via-open-saf-descriptors.md) | Storage-linked models read via open SAF descriptors |
| [`adr/0059-in-app-voice-tap-to-record.md`](adr/0059-in-app-voice-tap-to-record.md) | In-app Chat voice input is tap-to-record; an Omni recording is a pending chip sent as a normal turn |
| [`adr/0060-optional-tstt-c99-stt.md`](adr/0060-optional-tstt-c99-stt.md) | Optional `tstt` C99 offline speech-to-text |
| [`adr/0061-context-ceiling-128k-and-auto-answer-room.md`](adr/0061-context-ceiling-128k-and-auto-answer-room.md) | Context ceiling 512–131072 (step 256, default 4096) and one answer reservation for Auto and for the explicit thinking caps (amends [ADR 0034](adr/0034-reasoning-level-and-history.md) decisions 1 and 3) |
| [`adr/0062-on-device-dictation-and-speaker-annotation.md`](adr/0062-on-device-dictation-and-speaker-annotation.md) | On-device dictation and multi-speaker annotation studio |
| [`adr/0063-dictation-offline-asr-reuse.md`](adr/0063-dictation-offline-asr-reuse.md) | Dictation Studio offline ASR reuse (`tstt` / Cactus Whistle) |
| [`adr/0064-dictation-external-audio-import.md`](adr/0064-dictation-external-audio-import.md) | Dictation Studio offline external audio file import |
| [`adr/0065-parakeet-tdt-v3-multilingual-asr.md`](adr/0065-parakeet-tdt-v3-multilingual-asr.md) | Offline Polish & 25-language ASR via Parakeet TDT 0.6B v3 INT8 |
| [`adr/0066-on-device-neural-speaker-diarization.md`](adr/0066-on-device-neural-speaker-diarization.md) | On-device neural speaker diarization (pyannote-3.0 + 3D-Speaker CAM++) |
| [`adr/0067-live-streaming-asr-and-diarization.md`](adr/0067-live-streaming-asr-and-diarization.md) | Real-time live streaming ASR & experimental live diarization (Proposed) |
| [`adr/0068-local-health-matrix-breadcrumbs-and-watchdog.md`](adr/0068-local-health-matrix-breadcrumbs-and-watchdog.md) | On-device feature health matrix, breadcrumbs, and soft-ANR watchdog |
| [`adr/0069-opt-in-write-only-telemetry-relay.md`](adr/0069-opt-in-write-only-telemetry-relay.md) | Opt-in write-only telemetry relay and Developer Mode |
| [`adr/0070-kotlin-first.md`](adr/0070-kotlin-first.md) | Kotlin-first for new code; staged Java migration (supersedes [ADR 0027](adr/0027-kotlin-first-adoption-and-incremental-migration.md)) |
| [`adr/0071-optional-cactus-mirage-vision.md`](adr/0071-optional-cactus-mirage-vision.md) | Optional Cactus Mirage vision support model |
| [`adr/0072-paddleocr-quality-text-preprocessor.md`](adr/0072-paddleocr-quality-text-preprocessor.md) | PaddleOCR quality text preprocessor (Proposed) |
| [`adr/0073-unified-voice-pack-registry-and-modes.md`](adr/0073-unified-voice-pack-registry-and-modes.md) | Unified voice pack registry, diagnostics & extensible voice modes |
| [`adr/0074-lfm3-dflash2-drafters-and-one-tap-download.md`](adr/0074-lfm3-dflash2-drafters-and-one-tap-download.md) | Liquid AI LFM3 drafters (`DFlash2` & `DSpark`) and one-tap drafter download |
