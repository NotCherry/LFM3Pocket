# AGENTS.md — Hanami (LFM3Pocket) Engineering & AI-PR Contract

This file is the authoritative engineering contract for all AI coding agents (Antigravity, Cursor, Claude Code, Codex) and contributors working in `NotCherry/LFM3Pocket`. Read this before planning or editing code.

## 1. Architecture & High-Gravity Files
Hanami is an offline-first Android app (Java + Kotlin + Jetpack Compose + C++ JNI `llama.cpp` + Rust JNI `hanami_dizione` + optional Cactus Whistle STT).

Treat these four stateful hub files as **high-blast-radius zones** — prefer extracting cohesive helpers/sections instead of growing them:
- `app/src/main/java/com/notcherry/lfm3pocket/MainActivity.java` (**strict <= 600-line thin-host contract** enforced by `MainActivityCoordinatorsContractTest`)
- `app/src/main/java/com/notcherry/lfm3pocket/ChatSession.java` (turn lifecycle, KV/prompt-lookup state, attachments, compaction)
- `app/src/main/java/com/notcherry/lfm3pocket/ModelRuntime.java` (native handle lifetime, worker thread, voice/playback coordination)
- `app/src/main/cpp/native.cpp` (JNI bridge, llama.cpp sampler/decode loops, grammar/telemetry callbacks)

## 2. Non-Negotiable Runtime & Build Invariants
Violating any of these will break CI or cause production/release-only regressions:

1. **Inference Thread Isolation**:
   - `runtime.worker()` (`hanami-infer`) is reserved for llama.cpp inference and model lifecycle.
   - `AttachmentImportCoordinator`, `SearchSettingsSection`, and `ExternalToolsSettingsSection` MUST use `ioWorker`, never `worker`.
2. **Busy-State & OOM Integrity**:
   - `MainActivity.isBusy()` / busy gating must account for `attachmentCoordinator.isImporting()` and `modelImportCoordinator.isBusy()`.
   - Background coordinator tasks must catch `Throwable` (not only `Exception`) so OOM cannot permanently lock UI controls.
3. **JNI & R8 Release Parity (`app/proguard-rules.pro`)**:
   - Release APKs enable `minifyEnabled true` and `shrinkResources true`, while debug tests run unminified.
   - Any new Java/Kotlin class, interface, method, or field invoked via JNI (`GetMethodID`, `GetStaticMethodID`, `GetFieldID`, `FindClass`), Room, or WorkManager reflection MUST have an explicit `-keep` rule in `app/proguard-rules.pro`.
4. **JNI C++ Exception & Lazy-Grammar Safety**:
   - Never pass leading wildcards (`[\s\S]*`, `.*`) to `LAZY_TRIGGER_PATTERN` / `llama_sampler_init_grammar_lazy_patterns`.
   - Wrap `llama_sampler_sample` / `llama_sampler_accept` in `try { ... } catch (...)` inside `native.cpp` so C++ exceptions never abort JNI via `std::terminate()`.
5. **Room Database Schemas (`HistorySchema.kt`)**:
   - Never mutate an already-shipped `app/schemas/.../<version>.json`.
   - Any schema bump requires an explicit `Migration`, an exported `<version>.json`, and migration coverage in `HistorySchemaTest`.
   - `HistoryRepository.completeTurn` must preserve atomic SQLite unique-constraint rollback on cross-turn `requestId` conflicts.
6. **UI & Accessibility Contract**:
   - Zero ad-hoc hex colors in UI packages (enforced by `.github/scripts/check-ui-tokens.py` / ADR 0013).
   - Keep `WindowCompat.setDecorFitsSystemWindows(window, false)` + single-pass insets in `StillwaterUi.applySystemAndImeInsets` (no double status-bar/IME padding on API 26–34).
   - Every Settings and Chat control must remain unclipped at `fontScale = 2.0` and `InterfaceSize` presets (Compact/Default/Large) in both `en` and `pl`.
7. **Instrumentation Inventory Contract**:
   - Every new `app/src/androidTest/` test class MUST be registered in `DEEP_REQUIRED_CLASSES` (and helpers in `EXCLUDED_CLASSES` with justification) in `.github/scripts/assert-android-test-results.py`.
8. **Offline & Play Protect Sideload Safety**:
   - Never declare `NotificationListenerService` in the main manifest (see ADR 0029 & `assert-apk-android-compat.py --forbid-sideload-fraud-triggers`).
   - Keep 16 KB ELF alignment (`useLegacyPackaging false`) and Android 12–17 permission gates (ADR 0026).

## 3. PR Discipline & Mandatory Verification
- **Keep PRs single-concern and small**: target <= 400 net LOC and <= 10 files per PR unless performing a dedicated refactor or ADR-approved milestone.
- **Run `./scripts/verify-fast.sh` locally before opening or updating any PR** (runs all CI Python negative-control self-tests, static invariant audit, R8/JNI keep check, Room schema verifier, Android Lint, UI tokens, acceptance matrix, and JVM JUnit + property tests).
- **Never weaken or delete a failing test to get green** — diagnose whether the failure is a real production regression or an intentional UX contract change, and preserve full behavioral assertions.
- **Wait for full CI + Merge Queue green** (all 3 parallel E2E shards covering all 47 `DEEP_REQUIRED_CLASSES` `androidTest` classes + ARM64 build + R8 minified DEX bytecode check + Android Lint + static invariant audit) before merging.

## UI design standards (binding)

Before any UI change read `docs/design-standards.md` (taste and hard rules,
decided 2026-12-18) and `docs/DESIGN.md` (tokens). Non-negotiables: zero
emoji, class through removal, typography and spacing over borders and
chips, 16dp margin on an 8pt grid, one gold action per screen, app
language on every surface, human sentences instead of raw parameters.
A UI PR states how it satisfies the checklist in
`docs/design-standards.md`; breaking a rule on purpose requires naming
the rule and the reason in the PR description.

## Kotlin-first (ADR 0070)

New code is Kotlin; a new Java file needs justification in the PR
description (thin JNI facade or external-API requirement only). Async
is coroutines/Flow — no new `Thread`/`Handler`/`ExecutorService`/
callback interfaces; the `hanami-infer` thread stays, wrapped in a
dispatcher. State/results as `sealed`/`data class`, no `null` as an
error signal, no `!!` outside tests and the JNI boundary, typed JSON
via kotlinx-serialization only (no new manual `JSONObject`). Files
≤600 lines, functions ≤60. Java→Kotlin conversions: mechanical and
idiomatic passes in separate behavior-preserving PRs (≤400 net LOC,
tests first where missing, check R8 `-keep`). New tests in Kotlin
only. Do not convert C++/llama.cpp, Rust JNI, `NativeBridge`, or
`ModelRuntime` hot paths. Full rationale and migration stages:
`docs/adr/0070-kotlin-first.md`.
