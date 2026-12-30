# Atlas UI acceptance matrix

This is the **UI** test-to-requirement map for the Atlas redesign epic (tracker [#135](https://github.com/NotCherry/LFM3Pocket/issues/135) / U00). It tracks **UT-01..UT-08** only.

Stage 1 product capability remains governed by [`ACCEPTANCE_MATRIX.md`](ACCEPTANCE_MATRIX.md) (AT-01..AT-09) and tracker #4. **Atlas screenshots never flip AT rows to VERIFIED.**

Style guide: [`DESIGN.md`](DESIGN.md). E2E ID / flat-transcript contract: [`UI_E2E_CONTRACT.md`](UI_E2E_CONTRACT.md).

## Evidence levels

| Tier | Meaning |
| --- | --- |
| **JVM** | Pure unit contracts (parser, sanitizer, flat formatter, session snapshot). |
| **EMU-FAKE** | API 30 x86_64 emulator, real UI + deterministic fake; proves integration and stable IDs. |
| **Device visual** | Physical device visual verification (U16). Signs Atlas look for UT rows only. |
| **MISSING** | Owner identified; no qualifying evidence yet. |
| **PARTIAL** | Some evidence exists; full UT requirement not satisfied. |
| **VERIFIED** | Every stated UT condition has linked qualifying evidence (UI epic only — still does not imply AT VERIFIED). |

## Requirement-to-owner mapping

| ID | Requirement | Owner issues | Automated / doc evidence | Device visual | Status |
| --- | --- | --- | --- | --- | --- |
| UT-01 | Atlas theme tokens applied app-wide (Home / Chat / History / Settings) | [#118](https://github.com/NotCherry/LFM3Pocket/issues/118) U01, [#120](https://github.com/NotCherry/LFM3Pocket/issues/120) U03, [#126](https://github.com/NotCherry/LFM3Pocket/issues/126) U09, [#127](https://github.com/NotCherry/LFM3Pocket/issues/127) U10, [#128](https://github.com/NotCherry/LFM3Pocket/issues/128) U11, [#129](https://github.com/NotCherry/LFM3Pocket/issues/129) U12, [#130](https://github.com/NotCherry/LFM3Pocket/issues/130) U13, [#131](https://github.com/NotCherry/LFM3Pocket/issues/131) U14 | DESIGN.md + `PocketTheme` + `StillwaterUi.kt`; **2026-12 audit PRs [#624](https://github.com/NotCherry/LFM3Pocket/pull/624)–[#628](https://github.com/NotCherry/LFM3Pocket/pull/628)**: `check-ui-style-parity.py --baseline --fail-on-p1` (`P0=0, P1=0, P2=61`), API 30 & 35 screenshots ([run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)) | U16 physical-phone pass PENDING (device disconnected) | PARTIAL |
| UT-02 | Structured turns; no raw thinking / XML tags in answer body | [#122](https://github.com/NotCherry/LFM3Pocket/issues/122) U05, [#123](https://github.com/NotCherry/LFM3Pocket/issues/123) U06, [#125](https://github.com/NotCherry/LFM3Pocket/issues/125) U08 | JVM: `ChatSessionTest` structured+flat parity + think-tag strip; `ThinkingSanitizerTest`; `FlatTranscriptTest` / `FlatTranscriptFormatterTest`. U08 `ChatTurnList` + flat host on `chat_transcript`. EMU-FAKE: `ChatUiE2eTest.scriptedThinkTagsDoNotAppearInFlatTranscript` + `UiAuditSweepE2eTest` ([run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)) | Optional transcript screenshot PENDING | PARTIAL |
| UT-03 | Markdown + sources + media chips readable | [#124](https://github.com/NotCherry/LFM3Pocket/issues/124) U07, [#125](https://github.com/NotCherry/LFM3Pocket/issues/125) U08, [#129](https://github.com/NotCherry/LFM3Pocket/issues/129) U12 | JVM: `MarkdownParserTest`. `MarkdownBody` + ChatTurnList/history shared renderer; PR [#628](https://github.com/NotCherry/LFM3Pocket/pull/628) touch floors + `api35`/`api30` CI audit ([run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)) | Device read of sample turn PENDING | PARTIAL |
| UT-04 | Reasoning rail collapse/expand; stream cursor preserved | [#123](https://github.com/NotCherry/LFM3Pocket/issues/123) U06, [#125](https://github.com/NotCherry/LFM3Pocket/issues/125) U08, [#132](https://github.com/NotCherry/LFM3Pocket/issues/132) U15 | JVM: sanitizer extracts reasoning + streaming cleaned partial/`▌` in flat (`ChatSessionTest`); PR [#628](https://github.com/NotCherry/LFM3Pocket/pull/628) keyed `ReasoningRail` + `minimumInteractiveComponentSize()` + `Pr4aStillwaterContractTest` + `chat_after_send.png` ([run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)) | Device rail expand note PENDING | PARTIAL |
| UT-05 | Chat hero: model / search / settings out of primary viewport | [#127](https://github.com/NotCherry/LFM3Pocket/issues/127) U10, [#130](https://github.com/NotCherry/LFM3Pocket/issues/130) U13 | Settings host + `settings_open`; PRs [#624](https://github.com/NotCherry/LFM3Pocket/pull/624)–[#628](https://github.com/NotCherry/LFM3Pocket/pull/628) (`settings_list.png` & `settings_advanced.png` verified in [run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)) | Chat first-viewport screenshot PENDING | PARTIAL |
| UT-06 | History list/reader parity with live chat rendering | [#129](https://github.com/NotCherry/LFM3Pocket/issues/129) U12 | Shared turn/markdown/reasoning components; PRs [#626](https://github.com/NotCherry/LFM3Pocket/pull/626) (`Throwable` catches) & [#628](https://github.com/NotCherry/LFM3Pocket/pull/628) (`16dp` dialogs + `borderStrong`); EMU-FAKE green ([run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)) | Side-by-side history vs chat PENDING | PARTIAL |
| UT-07 | Tool card + consent chrome Atlas; Approve/Reject IDs stable | [#128](https://github.com/NotCherry/LFM3Pocket/issues/128) U11, [#131](https://github.com/NotCherry/LFM3Pocket/issues/131) U14 | Stable `tool_*` IDs in `ids.xml`; PR [#628](https://github.com/NotCherry/LFM3Pocket/pull/628) (`12dp` panel + flexible row + `minimumInteractiveComponentSize()`); `ToolChatE2eTest` / `ToolConsentE2eTest` + `tool_confirm_pending.png` ([run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)) | Tool/consent screenshots PENDING | PARTIAL |
| UT-08 | Existing Stage 1 chat E2E green (IDs + flat transcript contract) | [#121](https://github.com/NotCherry/LFM3Pocket/issues/121) U04, [#132](https://github.com/NotCherry/LFM3Pocket/issues/132) U15 | `UI_E2E_CONTRACT.md` (`187/187` `ids.xml`, PR [#625](https://github.com/NotCherry/LFM3Pocket/pull/625)) + JVM `FlatTranscriptFormatterTest`; U15 adaptations in [#137](https://github.com/NotCherry/LFM3Pocket/pull/137). **EMU-FAKE green on main:** [run 43703089138](https://github.com/NotCherry/LFM3Pocket/actions/runs/43703089138), post-audit 47-class deep gate green ([run 52612294931](https://github.com/NotCherry/LFM3Pocket/actions/runs/52612294931)). | N/A (CI evidence) | VERIFIED |

## Tracker closeout status (Phase 4)

| Code | Issue | Closeout note |
| --- | --- | --- |
| U15 | [#132](https://github.com/NotCherry/LFM3Pocket/issues/132) | Closed via [#137](https://github.com/NotCherry/LFM3Pocket/pull/137); Stage 1 EMU CI green on main ([run 43703089138](https://github.com/NotCherry/LFM3Pocket/actions/runs/43703089138)). |
| U16 | [#133](https://github.com/NotCherry/LFM3Pocket/issues/133) | **Operator physical-device R8 run still required** (Poco `FQA6JFUSGQDINFLJ` disconnected after restart; run `scripts/ui-audit-phone.sh` once reconnected) — leave open. |
| U17 | [#134](https://github.com/NotCherry/LFM3Pocket/issues/134) | README navigation + RELEASE Atlas-vs-AT note + matrix/DESIGN links refreshed. |

## Maintenance contract

1. Every Atlas UI PR identifies its **UT** ID(s) (and AT IDs if behavior overlaps Stage 1).
2. Update **Automated / doc evidence** only after the listed test or doc lands; link CI run or JVM class names.
3. **Device visual** updates come from a physical-device U16 check. Device visuals may move a UT row to PARTIAL/VERIFIED for *look*, but must not be used to mark AT-01..AT-09 VERIFIED.
4. If chat E2E or ID discovery regresses, demote UT-08 (and related rows) and reopen U15 / owning issues.
5. Keep this file’s UT-01..UT-08 rows present with owners and explicit status (mirror Stage 1 matrix maintenance spirit in short form).
6. Prefer EMU-FAKE for integration claims; never claim Stage 1 release readiness from Atlas chrome alone.

## Issue index (U00–U17)

| Code | GitHub | Title |
| --- | --- | --- |
| U00 | [#135](https://github.com/NotCherry/LFM3Pocket/issues/135) | Tracker: Atlas UI redesign |
| U01 | [#118](https://github.com/NotCherry/LFM3Pocket/issues/118) | `docs/DESIGN.md` Atlas style guide |
| U02 | [#119](https://github.com/NotCherry/LFM3Pocket/issues/119) | `docs/UI_ACCEPTANCE_MATRIX.md` |
| U03 | [#120](https://github.com/NotCherry/LFM3Pocket/issues/120) | `PocketTheme` Atlas (Compose) |
| U04 | [#121](https://github.com/NotCherry/LFM3Pocket/issues/121) | E2E transcript / semantics contract |
| U05 | [#122](https://github.com/NotCherry/LFM3Pocket/issues/122) | Structured chat snapshot |
| U06 | [#123](https://github.com/NotCherry/LFM3Pocket/issues/123) | Thinking / token sanitizer |
| U07 | [#124](https://github.com/NotCherry/LFM3Pocket/issues/124) | Markdown subset renderer |
| U08 | [#125](https://github.com/NotCherry/LFM3Pocket/issues/125) | Atlas `ChatTurnList` + Reasoning rail |
| U09 | [#126](https://github.com/NotCherry/LFM3Pocket/issues/126) | Home Atlas |
| U10 | [#127](https://github.com/NotCherry/LFM3Pocket/issues/127) | Chat shell declutter |
| U11 | [#128](https://github.com/NotCherry/LFM3Pocket/issues/128) | Composer + tool/media Atlas |
| U12 | [#129](https://github.com/NotCherry/LFM3Pocket/issues/129) | History Atlas + shared renderer |
| U13 | [#130](https://github.com/NotCherry/LFM3Pocket/issues/130) | Settings screen |
| U14 | [#131](https://github.com/NotCherry/LFM3Pocket/issues/131) | Consent + camera chrome pass |
| U15 | [#132](https://github.com/NotCherry/LFM3Pocket/issues/132) | E2E adaptation sweep |
| U16 | [#133](https://github.com/NotCherry/LFM3Pocket/issues/133) | Device visual checklist |
| U17 | [#134](https://github.com/NotCherry/LFM3Pocket/issues/134) | Docs closeout |
