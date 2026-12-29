# Atlas UI — E2E contract

Owner: [#121](https://github.com/NotCherry/LFM3Pocket/issues/121) (U04). Tracker: [#135](https://github.com/NotCherry/LFM3Pocket/issues/135).

Automator-facing chat contract for Atlas structured turns. Visual recipes live in [`DESIGN.md`](DESIGN.md); UT status in [`UI_ACCEPTANCE_MATRIX.md`](UI_ACCEPTANCE_MATRIX.md).

## Goals

1. Keep every existing stable ID in `app/src/main/res/values/ids.xml` (and current `testTag`s) discoverable.
2. Expose a **flat transcript** string on `chat_transcript` semantics even after bubble/turn UI lands.
3. Document how structured turns map into that flat text.

## Flat transcript format

Production helper: `com.notcherry.lfm3pocket.FlatTranscriptFormatter` (JVM-tested).

Lines (or concatenated blocks) must remain greppable by existing E2E:

| Marker | Meaning |
| --- | --- |
| `YOU` | User turn text |
| `LFM3` | Assistant answer body (cleaned — no raw thinking tags). This greppable marker stays `LFM3` so existing automators keep working. The visible role label is **Hanami**. |
| `▌` | Streaming cursor while generating |

Empty conversation placeholder (historical):

```text
No conversation yet.
```

### Structured → flat mapping

| Structured input | Flat output |
| --- | --- |
| Empty turn list | `No conversation yet.\n` |
| User turn `text` | `YOU\n{text}\n\n` |
| Completed assistant `text` | `LFM3\n{text}\n\n` then optional `[n] {title}\n{url}\n` sources |
| Streaming assistant `text` | `LFM3\n{text}▌` (no trailing blank line; sources omitted while streaming) |

**Rules**

- Reasoning rail content is **not** included in the flat string for v1; if included later, it must not re-introduce raw tag markers.
- Tool proposals / results stay reachable via tool IDs; do not rely solely on flat text for Approve/Reject.
- Partial streams update the active `LFM3` segment and keep `▌` until finish/cancel.
- Cancelled turns finish as completed assistant text **without** `▌` (same as today's `ChatSession.finish`).
- `FlatTranscriptFormatter` does **not** sanitize thinking tags; U06 supplies cleaned `text` before format.
- Production (U08/U15): ChatPanel owns a real Android `R.id.chat_transcript` TextView (sibling above the Compose Atlas turns — VISIBLE, non-zero bounds, in the accessibility tree). Its text/`contentDescription` come from the helper. Do not bury that host inside an occluded/alpha-0 Compose `AndroidView`, mark it `IMPORTANT_FOR_ACCESSIBILITY_NO`, or shadow it with a Compose `testTag` of the same resource-id.

### Formatter API

```text
FlatTranscriptFormatter.format(List<Turn>) -> String
FlatTranscriptFormatter.format(Turn...) -> String

Turn(role: USER|ASSISTANT, text: String, streaming: Boolean = false, sources: List<Source> = [])
Source(title: String, url: String)
```

Constants: `EMPTY_TRANSCRIPT`, `USER_MARKER` (`YOU`), `ASSISTANT_MARKER` (`LFM3`), `STREAM_CURSOR` (`▌`).

JVM evidence: `FlatTranscriptFormatterTest` (multi-turn, streaming cursor, cancelled, sources, cleaned pass-through).

## Stable IDs (must preserve)

Complete checklist from `app/src/main/res/values/ids.xml`:

| ID | Role |
| --- | --- |
| `model_configuration_scroll` | Model/config strip scroll host |
| `chat_status` | Status line |
| `chat_live_status` | Live generation status text |
| `chat_live_progress` | Live progress indicator |
| `chat_live_announcer` | Live region announcer |
| `chat_transcript` | Flat automator transcript host |
| `chat_input` | Composer field |
| `chat_send` | Send |
| `chat_stop` | Stop generation |
| `chat_new_chat` | Start a fresh in-app conversation (clears live transcript; persists new id) |
| `voice_record` | Voice input |
| `voice_speak` | Voice output |
| `import_model` | Model GGUF import |
| `import_projector` | Projector import |
| `chat_overflow` | Chat top-bar overflow menu (`History`, `Web search`, `Settings`) |
| `settings_back` | Leave Settings back to chat |
| `settings_prompt_lookup` | Prompt lookup decode (ngram-mod) toggle |
| `settings_bench_run` | Run llama-bench style pp/tg speed test |
| `settings_bench_result` | Wrapping benchmark report (pp, sequential tg, ngram-mod tg, accept %) |
| `settings_bench_copy` | Copy benchmark results |
| `settings_build_info` | Native build / ARM feature summary |
| `settings_save` | Save settings (not AlertDialog `android:button1`) |
| `search_save` | Save SearXNG endpoint / opt-in |
| `tool_details` | Tool card details |
| `tool_status` | Tool card status |
| `tool_approve` | Tool Approve |
| `tool_reject` | Tool Reject |
| `chat_camera` | Open camera |
| `camera_status` | Camera status |
| `camera_preview` | Camera preview |
| `camera_cancel` | Cancel capture |
| `camera_capture` | Capture |
| `chat_photo` | Photo picker (inside collapsible `chat_attach_tray`; expand via `chat_attach_toggle`) |
| `chat_attach_toggle` | Toggle button expanding/collapsing `chat_attach_tray` (`chat_photo`, `chat_camera`, `chat_document`) |
| `chat_attach_tray` | Collapsible attachment tray (`GONE` by default; auto-collapses on pick or IME open) |
| `settings_mode_normal` | Settings segmented switcher — Normal mode (default) |
| `settings_mode_advanced` | Settings segmented switcher — Advanced mode |
| `settings_normal_group` | Normal Settings sections container (Model, Appearance, Web Search, Workspace, Default Assistant) |
| `settings_advanced_group` | Advanced Settings sections container (Inference, Images, Background, Integrations, External Tools/MCP, Diagnostics) |
| `image_attachment` | Attachment row |
| `image_preview` | Attachment preview |
| `image_remove` | Remove attachment |
| `audio_attachment` | Pending voice-recording chip |
| `audio_remove` | Remove pending voice recording |
| `search_endpoint` | SearXNG endpoint field |
| `search_enabled` | Search opt-in checkbox |

**Compose `testTag` resource-id style** (package-qualified): same names as above via `"{package}:id/{name}"`. Host/history: `history_open`, `history_new_chat`, `home_new_chat` (and other host tags used by E2E) remain stable under U09/U12.

**Additive IDs (U11/U13/ADR 0047, ADR 0059):** `tool_open_settings`, `tool_risk`, `tool_result`, `settings_back`, `chat_overflow`, `chat_new_chat`, `settings_save`, `search_save`, `chat_empty_loading_model`, `chat_empty_loading_button`, `chat_model_loading_banner`, `chat_attach_toggle`, `chat_attach_tray`, `settings_mode_normal`, `settings_mode_advanced`, `settings_normal_group`, `settings_advanced_group`, `audio_attachment`, `audio_remove` — keep discovering the Stage 1 chat IDs above; do not replace them.

**Additional registered IDs in `app/src/main/res/values/ids.xml` (141 IDs synced):**
- **Chat / Home / History / Tool:** `chat_clear`, `chat_empty_open_settings`, `chat_retry_interrupted`, `chat_camera_chat`, `image_size_caption`, `tool_dismiss`, `tool_done`, `home_import_model`, `history_continue_chat`.
- **Camera chat (ADR 0071):** `camera_chat_preview`, `camera_chat_state`, `camera_chat_stop`, `camera_chat_chips`, `camera_chat_actions`, `camera_chat_input`, `camera_chat_send`, `camera_chat_talk`, `camera_chat_torch`, `camera_chat_flip`, `camera_chat_freeze`.
- **Settings chrome & groups:** `settings_group_normal`, `settings_group_advanced`, `settings_saved_confirmation`, `settings_search_input`, `settings_search_no_results`, `settings_default_assistant`, `open_model_uri`, `open_projector_uri`.
- **Draft / GPU / Reasoning (ADR 0051, 0052, 0054, 0061, 0074):** `settings_draft_status`, `settings_draft_pick`, `settings_draft_clear`, `settings_draft_download`, `settings_draft_cancel`, `settings_gpu_offload`, `settings_gpu_off`, `settings_gpu_vulkan`, `settings_gpu_opencl`, `settings_reasoning_level`, `settings_reasoning_auto`, `settings_reasoning_off`, `settings_reasoning_low`, `settings_reasoning_medium`, `settings_reasoning_high`.
- **Appearance & Language:** `settings_appearance`, `settings_interface_size`, `settings_interface_compact`, `settings_interface_default`, `settings_interface_large`, `settings_interface_slider`, `settings_interface_value`, `settings_language`, `settings_language_system`, `settings_language_english`, `settings_language_polish`, `settings_language_spanish`, `settings_language_portuguese`, `settings_language_german`, `settings_reply_language_auto`, `settings_reply_language_english`, `settings_reply_language_polish`, `settings_reply_language_spanish`, `settings_reply_language_portuguese`, `settings_reply_language_german`.
- **Images:** `settings_images`, `settings_image_prepare`, `settings_image_max_size`, `settings_image_max_384`, `settings_image_max_512`, `settings_image_max_768`, `settings_image_max_1024`, `settings_image_max_original`, `settings_image_crop`, `settings_image_quality`.
- **Web search:** `search_provider_searxng`, `search_provider_wikipedia`, `search_provider_brave`, `search_provider_tavily`, `search_api_key`, `search_test`, `search_test_status`.
- **Background, Loopback & Integrations:** `settings_keep_loaded`, `settings_idle_unload`, `settings_idle_off`, `settings_idle_15`, `settings_idle_60`, `settings_lock_preview`, `settings_loopback`, `settings_loopback_token`, `settings_network_tools`, `settings_notification_access`, `settings_notification_open_system`, `settings_notification_allowlist`, `settings_notification_save_allowlist`, `settings_calendar_status`, `settings_calendar_pick`, `settings_calendar_clear`, `settings_workspace_status`, `settings_workspace_pick`, `settings_workspace_clear`, `settings_contacts_status`, `settings_contacts_grant`, `settings_shortcut_add`, `settings_mcp_add`.
- **Voice, Speech & Mirage packs (ADR 0010, 0021, 0060, 0071, 0073):** `settings_tiny_voca_tts`, `settings_tiny_voca_download`, `settings_tiny_voca_cancel`, `settings_tiny_voca_remove`, `settings_tiny_voca_status`, `settings_cactus_whistle_download`, `settings_cactus_whistle_cancel`, `settings_cactus_whistle_pick`, `settings_cactus_whistle_clear`, `settings_cactus_whistle_status`, `settings_speech_input_tstt`, `settings_mirage_status`, `settings_mirage_download`, `settings_mirage_cancel`, `settings_mirage_pick`, `settings_mirage_clear`, `settings_tstt_download`, `settings_tstt_cancel`, `settings_tstt_pick`, `settings_tstt_clear`, `settings_tstt_status`.
- **Diagnostics & Developer Mode (ADR 0004, 0028, 0068, 0069):** `settings_crash_log_view`, `settings_crash_log_export`, `settings_crash_log_clear`, `settings_crash_log_text`, `settings_diag_copy_log`, `settings_diag_copy_chat_bundle`, `settings_diag_github_issue`, `settings_diag_paste_issue`, `settings_diag_lan_toggle`, `settings_diag_lan_url`, `settings_dev_opt_in_toggle`, `settings_dev_monitoring_status`, `settings_dev_relay_snapshot`, `settings_dev_self_check`, `settings_dev_relay_url_input`, `settings_dev_relay_url_save`, `settings_dev_relay_url_reset`.

**Compose-only tag note:** `chat_compact` is **not** currently registered in `app/src/main/res/values/ids.xml`; it exists only as a Compose `testTag` inside the composer overflow (`ChatComposer.kt:398`).

**Contextual visibility ([ADR 0047](adr/0047-quiet-chat-dock-and-normal-advanced-settings.md)):**
- `chat_photo`, `chat_camera`, and `chat_document` start collapsed inside `chat_attach_tray`; tap `chat_attach_toggle` (`SettingsScrollHelper.openAttachTray`) before clicking them.
- `voice_speak` is a quiet action under the last assistant answer, visible only once a reply exists or speech playback is active; nothing docks below the composer pill (#567). There is no `chat_live_mode` strip: turn state is the one `chat_live_status` line, web-search mode shows in the chat header.
- `chat_stop` renders only while generation/speech/recording/import is active (`assertNull` when idle).

**Do not** rename or remove IDs to “look cleaner.”

## Settings navigation (U10 / U13 / U15 / ADR 0047)

Model import, inference steppers, and SearXNG controls live on the **Settings host** (hidden until opened), organized into **Normal** (default) and **Advanced** modes. EMU-FAKE tests that touch `model_configuration_scroll`, `import_*`, `settings_*`, or `search_*` must:

1. Wait for chat ready (`chat_send`).
2. Open Settings via `chat_overflow` → Settings.
3. Select the owning mode via `settings_mode_normal` (Model, Appearance, Web Search, Workspace, Default Assistant) or `settings_mode_advanced` (Inference, Images, Background, Integrations, External Tools/MCP, Diagnostics) — `SettingsScrollHelper.scrollToViewId` switches automatically via the real tab when needed.
4. Interact inside `model_configuration_scroll`.
5. Save using the active mode's contextual footer button: `search_save` is visible in **Normal** mode; `settings_save` is visible in **Advanced** mode (never `android:button1`).
6. Return to chat via `settings_back` before asserting `chat_send` / composer IDs (those hosts are `GONE` while Settings is open).

Scripted fixtures that emit raw think tags must leave **no** `<think>` / `</think>` markers in `chat_transcript` (see `ChatUiE2eTest.scriptedThinkTagsDoNotAppearInFlatTranscript`).

## Dependency note

U15 adapts Stage 1 E2E selectors/navigation after Atlas Settings host + flat transcript wiring. Do not delete assertions; fix navigation and Save IDs here.

## Out of scope here

- Visual Atlas recipes → [`DESIGN.md`](DESIGN.md)
- UT status tracking → [`UI_ACCEPTANCE_MATRIX.md`](UI_ACCEPTANCE_MATRIX.md)
- Changing AT-01..AT-09 VERIFIED rules
- ChatTurnList / Reasoning rail UI (U08)
