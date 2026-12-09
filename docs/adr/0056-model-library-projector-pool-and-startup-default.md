# ADR 0056 — Unified Model & Projector Library, Startup Default Modes, and Storage Retention

- Status: Accepted
- Date: 2026-12-06
- Related: [ADR 0024](0024-settings-section-controllers.md), [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md), [ADR 0047](0047-quiet-chat-dock-and-normal-advanced-settings.md), [ADR 0058](0058-storage-linked-models-read-via-open-saf-descriptors.md)

## Context

Previously, Hanami persisted only a single `(model, mmproj)` slot in `MainActivity` `SharedPreferences`. That single-slot model created four recurring usability and reliability problems:

1. **Silent loss of prior models and projectors**: Importing a second private `.gguf` deleted the previous imported `.gguf` and its projector from `files/models/`. Opening a second Storage Access Framework (SAF) `content://` model recorded the URI in `ExternalModelStore`, but `ExternalModelStore.list()` was never exposed in the UI and loading a second model wiped `mmproj`, so switching back forgot the projector.
2. **Ambiguous startup default vs. currently loaded weights**: Users had no clear indication of which model was loaded in memory versus which model would auto-load on next launch.
3. **No reusable projector pool**: Multimodal projectors (`mmproj`) had to be re-picked from scratch whenever switching models, even though `GgufSelection` already parses GGUF metadata (`general.architecture`, model family/size, `lfm3.embedding_length`, `clip.*.projection_dim`, and `clip.*.projector_type`).
4. **Kotlin-first alignment**: Per [ADR 0027](0027-kotlin-first-adoption-and-incremental-migration.md), new non-JNI domain modules, dialogs, and unit tests are authored in Kotlin.

## Decision

1. **Unified Library Persistence (`ModelLibraryStore.kt`)**:
   - Store a versioned JSON document under `MainActivity` `SharedPreferences` (`model_library_json`, `startup_default_mode`) containing `SavedModel[]`, `SavedProjector[]`, `defaultModelId`, `startupDefaultMode`, and a one-time `migratedLegacy` flag.
   - Maintain a process-scoped snapshot cache keyed by raw preference strings so `snapshot()` on the UI thread (`MainActivity.updateControls`, `ComposeHostActivity`) performs zero disk or GGUF header I/O. One-time legacy migration (`reconcile`) and lazy SAF metadata backfilling run only on background worker threads.
   - **Corrupt JSON safety**: If `model_library_json` fails to parse, copy the raw string to `model_library_json_corrupt_backup` and refuse to overwrite `model_library_json` or clear legacy `model`/`mmproj` preferences during `reconcile()`.
   - **Outward legacy compatibility sync**: Whenever a library mutation changes the startup default or its effective projector, sync legacy `MainActivity` keys (`model`, `model_name`, `mmproj`, `projector_name`) outward so cold preload and test fixtures stay consistent. Because `migratedLegacy` prevents repeated legacy import, syncing an `AUTO`-matched projector into `mmproj` never flips the model from `AUTO` to `EXPLICIT`.

2. **Storage Retention Policy Change (Explicit Removal over Auto-Deletion)**:
   - Importing a second `.gguf` into private `files/models/` storage no longer deletes previously imported models or projectors.
   - Each saved item displays its source (`Storage link` vs. `App copy`) and disk size, the Settings hub displays total private app storage used by saved copies, and removing an item prompts for confirmation (showing freed storage for private copies, or clarifying that removing a storage link leaves the original file untouched).

3. **Configurable Startup Default Mode (`PINNED` vs. `LAST_LOADED`)**:
   - `PINNED` (default): Loading or importing another model switches the active model in RAM immediately while leaving the pinned `★ Default` startup model intact until the user taps **Set default**. (When the library is empty, the first saved model is auto-pinned as default.)
   - `LAST_LOADED`: Any model that loads successfully automatically becomes the startup default, while all previously saved models and their projector pairings remain preserved in the library.

4. **Reusable Projector Pool & Per-Model Pairing (`AUTO` / `EXPLICIT` / `TEXT_ONLY`)**:
   - `GgufSelection.inspectSummary` extracts family identity, embedding/projection dimensions, and Vision/Audio/Omni modality flags.
   - Each `SavedModel` tracks `projectorPreference`:
     - `AUTO` (default): automatically resolves the newest compatible `SavedProjector` from the pool.
     - `EXPLICIT`: pins a user-chosen `SavedProjector` ID (falls back to `AUTO` if that projector is removed from the library).
     - `TEXT_ONLY`: explicit user detach; suppresses auto-matching until changed.
   - Failed SAF opens (`openExternalDocument`) roll back `ExternalModelStore` entries (`forget`) if the URI was not already saved, preventing broken URIs from polluting the library.

5. **Quick Switcher & Runtime Guard (`ModelQuickSwitcherDialog.kt`, `ModelRuntime.java`)**:
   - Expose quick switching from both the Home model readiness strip (`ComposeHostActivity`) and the Chat overflow menu (`ChatShellSection`).
   - Home-initiated model switches (`ModelRuntime.loadSavedModelAsync`) guard against `isLoading`, `isUnloading`, `isGenerating`, and active voice/speech playback both on entry and on the `hanami-infer` worker before touching the native handle.

## Consequences

- **Positive**: Users can keep multiple GGUF models and multimodal projectors, see at a glance what is loaded vs. pinned for startup, auto-pair or detach projectors cleanly, and switch from Home, Chat, or Settings without losing previous setups.
- **Negative / Risks**: Retaining multiple private `.gguf` imports increases app storage usage if users choose *Import copy* repeatedly instead of *Link from storage*; mitigated by prominent size badges, total storage readout, and `Storage link` highlighted as the primary option.
