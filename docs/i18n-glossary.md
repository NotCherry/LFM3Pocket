# Hanami i18n glossary

Rules for translating Hanami UI strings (`app/src/main/res/values*/strings.xml`).
Lint enforces completeness: `MissingTranslation` and `HardcodedText` are errors
(`app/lint.xml`). Debug builds ship `en-XA`/`ar-XB` pseudolocales
(`pseudoLocalesEnabled`) to catch hardcoded text and layout truncation.

## Never translate (keep verbatim in every language)

- **Hanami** — product name. Also in compounds: "Hanami Chat", "Hanami Dictation".
- **LFM3**, **LFM3-Omni**, **Omni** — model family names.
- **GGUF** — model file format.
- **MCP** — protocol name ("MCP server" translates only "server").
- **Obtainium** — distribution app name.
- **SearXNG**, **Obsidian**, **Cactus Whistle**, **tstt** — third-party/product names.
- **nightly** / **stable** — release channel names, kept as-is (like version names).
- File extensions, URLs, shell/code identifiers, `%1$s`-style placeholders.

Pure proper-noun strings also carry `translatable="false"` in
`values/strings.xml` (e.g. `app_name`, `search_provider_searxng`) so machine
translation never mangles them; do not add copies of those to other locales.

## Translate consistently

| EN term | Rule |
| --- | --- |
| model | Translate the word (PL: model), keep model names verbatim. |
| vault | Keep "vault" untranslated in all languages — it is a Hanami feature name (the on-device knowledge vault), not a generic noun. |
| Approve / Reject | Translate (PL: Zatwierdź / Odrzuć); these are safety-critical buttons, never leave in English. |
| token | Keep "token" (PL: token); pluralize per language rules. |
| prompt | Keep "prompt" (PL: prompt); do not render as "polecenie"/"zapytanie". |
| projector (vision) | Translate descriptively (PL: projektor wizji). |
| loopback | Keep "loopback". |
| draft model | Translate "draft" (PL: model draft / wersja robocza — keep "draft" if space is tight). |

## Mechanics

- **Placeholders** are positional (`%1$s`, `%2$d`). Keep every placeholder,
  exactly once, with the same type; word order may change around them.
- **Plurals** use `<plurals>` with `getQuantityString` /
  `pluralStringResource`, never `"%1$d item(s)"`. Categories per language:
  EN/ES/PT/DE `one`/`other`; PL `one`/`few`/`many`/`other`;
  HI `one`/`other`. `other` is mandatory everywhere.
- **Numbers and dates** shown to the user use the app locale
  (`Locale.getDefault()` after the language switcher, or an explicit locale
  parameter). Technical formats (logs, file names, hashes, wire protocols,
  tok/s diagnostics) stay `Locale.US`/`Locale.ROOT` on purpose.
- **Length**: buttons and chips must survive +30% expansion (German).
  Prefer short forms; check pseudolocale `en-XA` before merging a language.
- **Tone**: short, adult, direct. No marketing filler, no exclamation marks
  in status/error messages. Errors say what failed and, when known, why.
- **Model-facing text is not UI**: tool result messages, system prompts and
  telemetry/diagnostic titles stay in English by design and are not in
  `strings.xml`. Do not "fix" them into resources.
- New string = same PR adds every shipped locale (lint fails otherwise).
  Machine translation is fine as a first pass if placeholders, glossary
  terms and button length are reviewed by a second pair of eyes.
