# Hanami — UI design standards

Authoritative, binding standard for every screen, panel, card, dialog, and
notification surface in Hanami. Decided by Dawid on 2026-12-18 after a
panel-by-panel audit on a real device. Read this before touching UI code;
`docs/DESIGN.md` carries the token-level system, this file carries the taste.

The standard in one sentence: **class through removal** — no template look,
no emoji, typography and spacing do the work, one focus per screen.

## Principles

| Principle | Meaning in Hanami |
|---|---|
| Focus | One screen, one decision. Tasks without a composer, chat without a cockpit, consent without a form. |
| Simplicity by removal | Emoji, icon tiles, chips, cards-in-cards, and duplicated headings are deleted, not redesigned. Every removal is a feature. |
| Typography is the interface | Hierarchy comes from size, weight, and spacing — never from a border or a fill. Serif for the brand, questions, and answers; sans for work. Numbering (01–06) is the only list ornament. Calligraphy over decoration. |
| Spacing | 16dp screen margin, 8pt grid. Sections are divided by air and a hairline, not by a card frame. A screen should read like a page of a well-set book that happens to be an app. |
| Gold means something | The accent appears only for: the one primary action on a screen, the active navigation mark, and the source rule of a citation. Nowhere else. |
| Identity, refined | Serif + gold + warm black stay, but tuned: muted gold, ivory instead of white, warm black instead of pure black. |
| Icons only when functional | Thin line icons for attach / voice / send in the composer. Navigation is text with a hairline under the active tab. No icon tiles, no glyph soup. |
| Human language | The user approves sentences, not parameters: "Set a timer for 5 minutes?", never `seconds: 300`. File names (`mmproj-….gguf`) are not UI copy; benefits are ("vision and voice ready"). |
| One language | Every status, label, and card in the app language, 100%. A mixed-language screen is a trust bug, severity P0. Status is shown once, in one line — never duplicated, never leaking into another panel. |
| Honest states | Empty states say why, what happens next, and how far along things are. Loading, error, and success follow the same one-line pattern. |
| Primary action earns its place | One gold action per screen, enabled only when it makes sense (Send is quiet until there is text). Destructive actions never sit next to the primary action. |
| Consent is the heart | Approve/Reject is a human question with consequence, risk, reversibility, and expiry. After the decision the card becomes the result in place — no stale duplicate text in the transcript. One template for timer, calendar, vault, MCP, and Reflexes. |

## Hard rules (review blockers)

1. **Zero emoji** in UI copy, strings, and code comments that render. Zero
   pictographic glyphs as decoration. Functional line icons only.
2. **No cards by default.** A card must wrap a discrete interaction
   (consent, a resolved denial). If removing the border does not hurt
   understanding, remove the border.
3. **No chips for decoration.** Status is one quiet line, not a pill cluster.
4. **16dp margin, 8pt grid.** No ad-hoc spacing; use `AtlasSpacing` tokens. (Was 28dp until 2026-12-22: on a phone it squished content, 46dp per side once card padding stacked on it.)
5. **One gold action per screen.** If two things are gold, one of them is wrong.
6. **App language everywhere.** Hardcoded English status text in a Polish UI
   (or any locale mismatch) does not merge. Strings go through resources
   for every shipped locale.
7. **Human parameters.** Raw tool arguments, JSON keys, file names, and
   model syntax (`[cite: …]`) never reach the surface. Translate or hide.
8. **No duplicated status.** The same fact appears once. Chat status never
   renders above Settings; a decided consent never re-asks in the transcript.
9. **Touch and type floors stay:** 48dp touch targets, unclipped at
   `fontScale = 2.0` and every `InterfaceSize` preset, TalkBack labels on
   every control. Elegance never trades against accessibility.
10. **Zero ad-hoc hex colors** in UI packages (ADR 0013, `check-ui-tokens.py`).
    New color needs a token in `AtlasColors` and a row in `docs/DESIGN.md`.

## 2A Pill & Hairline standard (2026-12-30 refinement)

Every new or refactored Settings sub-screen, onboarding prompt, and model/pack download flow uses the **2A Pill & Hairline** template — matching `Home`, `Tasks`, `History`, `About`, `Voice`, and the `Settings` index list:

- **Open `#0E0E0C` canvas.** No outer `settingsCard` wrapper around full-screen Settings sub-pages, no nested card-in-card boxes, and no 2×2 bordered button grids.
- **Muted uppercase kickers (`#8F897C`).** Section kickers (`RECOMMENDED`, `ACTIVE`, `STARTUP`, `SAVED MODELS`, `ADD FILES`) stay `inkMuted` — never gold.
- **Flat hairline rows (`48dp+`).** Secondary items, toggles, model/projector entries, and file pickers use crisp horizontal rows (`ink` label left, `inkMuted` value + `›` chevron right) separated only by `1dp` `borderSubtle` (`#23221F`) hairlines. Secondary actions and destructive controls (`Cancel`, `Delete partial`, `Remove`) use quiet `TextButton`s — never bordered red boxes.
- **One full-width `CircleShape` pill CTA.** When a screen has a clear single next action (e.g., `Download model`, `Resume download`, `Start a task`), render it as a borderless full-width `CircleShape` candle pill (`min 48dp` height, matching `AboutFooter` and `History`'s `New chat` pill). Never add a competing gold button or decorative glyph (`★`) on the same screen.
- **Serif hero + tabular mono.** Product/model names in open top prompts (`Home`, `Empty Chat`, `Model`) use `type.title` (serif, `atlas.ink`); `type.mono` is reserved strictly for numeric readouts (sizes, RAM, percentages, context/thread counts, code, paths).
- **Thin `3dp` rounded progress + human step labels.** Download progress uses a `3dp` rounded bar (`accent` on `border`), human-readable step text (`Step 1 of 2 · Language model`), and a split byte/ETA metadata line underneath.
- **Bottom hairline footnote.** One-time network / privacy / license disclosures sit as a quiet `borderSubtle`-topped footnote (`History` footer pattern) rather than bloating the top prompt.

## Per-panel direction (2026-12-18 audit)

| Panel | Direction |
|---|---|
| Home | A desk, not a poster: status, continue the last conversation, three starter tasks, bottom navigation. No model yet → the **borderless 2A pill download prompt** is the primary action on Home, not a boxy card buried in Settings. |
| Tasks / Recipes | Numbered typographic list, no icons, no chips, requirement stated in the description, no composer on this screen. |
| Chat | Status once in one line, one-line title, quiet text actions under the answer, composer is a single pill, Send active only with text, Compact/Clear/Trace behind overflow. |
| Approve / Reject | Human question in serif, four facts (what, where, reversible?, expires), decision resolves in place. |
| History | Clean previews (no model syntax), grouped Today/Yesterday, swipe + undo, delete-all at the bottom with confirmation. |
| Voice / Dictation | One recommended pack for the user's language with progress; the full catalog lives under "All models". Recording disabled states carry a reason. |
| Settings | Search, rows of value + chevron, instant save with confirmation, file details only after entering Model. No sticky save bar over unrelated sections. |
| Settings → Model | **2A Pill & Hairline**: no outer card, no nested boxes, no 2×2 button grid, no `★` star glyph. One-tap download sits on top when 0 models exist (serif name + full-width pill CTA); below it, flat hairline rows for `Startup`, `Saved models`, and `Add files`, plus a bottom privacy/license footnote. |
| Reflexes | Progress toward the first candidate, the promise of consent, and a Home card when a candidate exists — not the bottom of the longest scroll in the app. |
| About / Offline | Three statements (privacy, protected actions, Reflexes), version from build metadata, a starter-task call to action. Not a wall of text. |
| Navigation | Constant bottom navigation, text only: Chat / Tasks / History / Voice / Settings, gold hairline on the active tab. One back-label convention. |

## How to verify a UI change

- Paparazzi goldens across shipped locales × `fontScale = 2.0`.
- A real-device pass (POCO over ADB) for anything that changes layout,
  navigation, or consent — screenshots before/after in the PR.
- The checklist above, line by line, in the PR description. If a rule is
  broken on purpose, say which one and why; silence is not approval.
