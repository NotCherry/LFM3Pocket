# ADR 0070 — Kotlin-first for new code; staged Java migration

- Status: Accepted
- Date: 2026-12-14
- Related: [`AGENTS.md`](../../AGENTS.md), supersedes [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md)

## Context

A full language audit of v0.41.0 (2026-12-14) found the app is majority
Java: Kotlin is 39.3% of `app/src/main` (77 files / 23,066 lines) versus
Java at 60.7% (209 files / 35,667 lines); tests are 18.3% Kotlin.
Newer areas are already 100% Kotlin (dictation, telemetry, UI theme)
and idiomatic (87 `data class`, 87 `when`, only 4 `!!`), but the
concurrency model is pre-Kotlin: zero `suspend` functions in the app,
`StateFlow` in exactly one file, and on the Java side ~2,018 manual
null checks, 136 `synchronized`, 59 `ExecutorService`, 38 `Handler`,
15 callback interfaces, and 85 hand-written `JSONObject` sites despite
kotlinx-serialization already being a dependency. MCP/networking is
0% Kotlin, tools 2.4%, runtime/JNI 1.6%, UI screens 46.3%. God files:
`ModelRuntime.java` (2,038 lines), `ChatSession.java` (1,867),
`DictationScreen.kt` (1,339), `MainActivity.java` (1,193). 126 Java
files are ≤120 lines (6,994 lines total) — cheap mechanical-conversion
material.

The complexity worth removing is not Java syntax; it is manual
threading, callbacks, null checks, and hand-built JSON. A big-bang
rewrite would put the inference core at risk for cosmetic gain.

## Decision

1. **New code is Kotlin.** Java is allowed only as a thin JNI facade or
   where an external API requires it; every new Java file needs a
   justification in the PR description.
2. **Async = coroutines/Flow.** No new `Thread`, `Handler`,
   `ExecutorService`, or callback interfaces. UI state as `StateFlow`,
   events as `SharedFlow`, one-shot work as `suspend`. The dedicated
   `hanami-infer` inference thread stays, wrapped in a dispatcher.
3. **Model state and results with types.** `sealed class/interface`
   for screen states and operation results, `data class` for models,
   `Result`/sealed for domain errors. No `null` as an error signal, no
   exceptions in normal control flow.
4. **Null-safety without exceptions.** No `!!` outside tests and the
   documented JNI boundary. Platform types from Java/JNI are narrowed
   to nullable/non-null immediately in the facade.
5. **Typed JSON only.** New JSON parsing/building exclusively via
   kotlinx-serialization with `@Serializable` data classes. Manual
   `JSONObject` only when migrating existing code.
6. **Size limits.** File ≤600 lines (hard limit 800), function ≤60
   lines, nesting ≤4 levels. Oversized files get split at the next
   change; do not add code to them.
7. **Idioms with restraint.** `when` over if-else chains, functional
   collections where clearer, scope functions only when they shorten
   without hiding side effects. Extension functions for Android/View
   APIs, not domain logic.
8. **Java→Kotlin conversion:** mechanical and idiomatic passes in
   separate PRs; a conversion PR changes no behavior; ≤400 net LOC;
   tests before conversion where missing; check R8 `-keep` rules for
   classes used via JNI/Room/WorkManager.
9. **Tests:** new tests in Kotlin only; `kotlinx-coroutines-test` for
   Flow/coroutines; existing Java tests convert only on major rework.
10. **Tooling:** detekt + ktlint in CI for Kotlin (warnings first);
    fix warnings in touched files, not en masse.

### Migration stages (by ROI / risk)

- **Stage 0 (now):** this ADR + AGENTS.md entry + detekt/ktlint in CI.
- **Stage 1:** mechanical conversion of small Java files (≤120 lines)
  in batches of 5–10; new tests Kotlin-only. Kotlin share ~39% → ~50%.
- **Stage 2:** Kotlin inference facade `Flow<Token>` over
  `NativeBridge`; MCP client on coroutines + kotlinx-serialization;
  one generic `PackDownloader` with progress Flow replacing the five
  duplicated download families; chat state as `StateFlow`.
- **Stage 3:** settings sections Java → Compose, one per PR; tool
  definitions as data (`data class`/sealed) with typed JSON calls;
  `MainActivity` becomes a thin Compose host. Share ~75–85%.
- **Stage 4:** `ChatSession`/`ModelRuntime` only by extracting pure
  parts during functional changes; full conversion once below ~800
  lines and covered by characterization tests. Target 85–90% Kotlin
  in the app, >50% in tests, reached organically.

### Explicitly out of scope

C++/llama.cpp, the Rust JNI crate, the `NativeBridge` facade, hot
paths in `ModelRuntime` until the file is split, working Java tests,
and Python CI scripts stay as they are. Kotlin there would add churn,
not clarity.

## Consequences

- New features stop adding to the Java concurrency/JSON debt; the
  share of Kotlin rises with normal work instead of a rewrite.
- Reviewers (human and AI) get a checkable list: new file in Kotlin,
  no new threads/handlers/callbacks, sealed/data states, no `!!`,
  typed JSON, size limits, Kotlin tests, behavior unchanged in
  conversion PRs.
- Cost: detekt/ktlint setup and warning noise initially; conversion
  PRs compete with feature work, so stages are opportunistic, not
  deadline-driven.

## Alternatives considered

- **Big-bang rewrite to 100% Kotlin:** rejected — high regression risk
  in the inference core, months of churn, mostly cosmetic gain.
- **Status quo (Java where it exists, Kotlin ad hoc):** rejected —
  every new callback/`JSONObject` site compounds the exact complexity
  the audit identified.
- **Kotlin only for UI:** rejected — the largest wins (MCP client,
  downloader, inference facade) are below the UI layer.
