# Kotlin-first Migration Progress (ADR 0070)

Tracking autonomous execution of [ADR 0070](adr/0070-kotlin-first.md) and the `AGENTS.md` Kotlin-first contract.

## Overall Metrics (`app/src/main/java`)

| Milestone | Kotlin Files | Kotlin Lines | Java Files | Java Lines | Kotlin % |
| --- | ---: | ---: | ---: | ---: | ---: |
| Baseline (2026-12-14, post PR #424) | 104 | ~21,300 | 182 | ~32,900 | 39.3% |
| End of Stage 1 (2026-12-15, post PR #439) | 194 | 30,122 | 92 | 29,536 | **50.5%** |

## Stage 1 — CI Static Analysis + Small Java Files (Complete)

### Merged PRs
- **PR #425** (`eaf7c8b`) — Wired baselined `:app:detekt` (`maxIssues: 0`, `ignoreFailures = false`) and `:app:ktlintCheck` (warning-only with `.editorconfig` Composable naming rule) into CI `JVM unit contracts` and `scripts/verify-fast.sh`. Fixed `runKtlint*` missing dependency on `:app:generateTelemetryConfig`.
- **PR #426** (`5a763da`) — Batch 3 (10 files): `ReminderScheduler`, `CalendarGateway`, `ContactsGateway`, `AndroidActionExecutor`, `ApplicationActionExecutor`, `SettingsActionExecutor`, `ClipboardShareActionExecutor`, `FlashlightActionExecutor`, `MessageActionExecutor`, `TimerActionExecutor`.
- **PR #427** (`2162dcc`) — Batch 4 (10 files): `SettingsUiFactory`, `MainActivitySettingsHost`, `OmniSpeechInputProvider`, `SpeechInputProviders`, `SttProvider`, `ModelDownloadProgressRelay`, `ModelDownloadJobStop`, `AndroidMicrophone`, `ModelDownloadForeground`, `ModelDownloadTask`.
- **PR #428** (`dbbba22`) — Batch 5 (10 files): `OpenConversation`, `CurrentTimeTool`, `ExternalToolProvider`, `VolumeActionExecutor`, `TinyVocaPackManifest`, `AndroidClockTimer`, `ModelDownloadOutcomes`, `SearchProvider`, `ReminderActionExecutor`, `AndroidFlashlightCamera`.
- **PR #429** (`d087151`) — Batch 6 (10 files): `SpeechWav`, `SpeechReplyRouter`, `MessageDraftStore`, `AndroidPlaybackFocus`, `AndroidSettingsLauncher`, `HanamiNotifications`, `VoiceAudioCapability`, `TsttSttProvider`, `AndroidTextActions`, `GpuBackend`.
- **PR #430** (`c6f1b44`) — Batch 7 (10 files): `ModelDownloadCancelToken`, `TextActionController`, `TimerController`, `VoiceToolPromptCard`, `RuntimeNotice`, `AndroidAudioVolume`, `SettingsPageController`, `AndroidMessageActions`, `ModelImporter`, `AndroidClockAlarm`.
- **PR #431** (`6e4f980`) — Batch 8 (10 files): `WorkManagerReminderScheduler`, `RuntimeServiceStarter`, `TsttModelManifest`, `ContactsActionExecutor`, `SearchEndpointPolicy`, `ModelDownloadNotifications`, `ModelRuntimeVoiceCallbacks`, `AndroidInstalledAppLauncher`, `FlashlightController`, `AlarmActionExecutor`.
- **PR #432** (`f950461`) — Batch 9 (10 files): `MessageActionController`, `VolumeController`, `DocumentChunker`, `McpEndpointPolicy`, `TinyVocaSentenceSplit`, `SearchConfig`, `StrictToolJson`, `WorkspaceGateway`, `InferenceSettings`, `ReasoningLevel`.
- **PR #433** (`1707800`) — Batch 10 (10 files): `AlarmController`, `CalendarActionExecutor`, `HistoryMediaCleanup`, `ImageAttachmentFiles`, `InstalledAppController`, `LfmToolGrammar`, `ProcessingTelemetry`, `SettingStepperHelper`, `SystemSpeechEngineSlot`, `VoiceSilenceTrim`.
- **PR #434** (`2a9bc3b`) — Batch 11 (11 files): `AndroidContactsGateway`, `AndroidSpeechTrack`, `DeviceResourceMonitor`, `ImageGeometry`, `InterfaceSize`, `LocalDiagnostics`, `ModelFileSource`, `NotificationAccess`, `NotificationListActionExecutor`, `SafeCalculator`, `ThinkingSanitizer`.
- **PR #439** (`ca1a23f`) — Batch 12 (9 files): `AssistEntryActivity`, `HanamiRecognitionService`, `HanamiVoiceInteractionService`, `HanamiVoiceInteractionSessionService`, `InferenceEngine`, `ModelDownloadJobService`, `ModelDownloadReceiver`, `ModelDownloadWorker`, `ReminderWorker`.

### Documented Java Exceptions (Remaining Small Files)
- `ReleaseVersion.java` — compiled and executed directly via `javac`/`java` in `gradle/hanami-version.gradle` and `.github/workflows/release.yml`.
- `TinyVocaPhonemizerBridge.java` — thin Rust JNI bridge (out of scope per ADR 0070).
- Download tasks/stores (`CactusWhistle*`, `Tstt*`, `TinyVoca*`) — deferred to Stage 2 `PackDownloader` consolidation.
- Legacy settings sections (`DefaultAssistantSettingsSection`, `ModelImportSettingsSection`, `WorkspaceSettingsSection`) — deferred to Stage 3 Compose migration.

### Issues Encountered & Resolutions
1. **CI `runKtlintCheckOverMainSourceSet` failure**: scanned generated telemetry sources without depending on `:app:generateTelemetryConfig`. Resolved in PR #425 with explicit task dependency + `generated/` filter exclusion.
2. **Java↔Kotlin interop edge cases**: preserved exact Java semantics via `@JvmSuppressWildcards` (`ExternalToolProvider`), `Pattern.compile(...).split` (`AlarmActionExecutor`), `trim { it <= ' ' }`, `val isFoo` property getters (`ModelDownloadCancelToken`, `ModelRuntimeVoiceCallbacks`), and Kotlin 2.2.20 JVM default interface methods (`InferenceEngine`).
3. **Android Lint `NewApi` on extracted helper**: caught in pre-push review on `ModelDownloadJobService.startDownloadJob` and fixed with `@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)`.
4. **E2E shard flake rerun**: `gh run rerun --failed` left stale attempt-1 XML for the inventory check; full `gh run rerun` resolved cleanly.

## Stage 2 — Concurrency & Async Architecture (In Progress)
- [ ] `Flow<InferenceEvent>` inference facade over `InferenceEngine` (`hanami-infer` dispatcher + structured concurrency cancellation)
- [ ] MCP client on coroutines + `kotlinx-serialization`
- [ ] Generic `PackDownloader` with `Flow` progress replacing duplicated download families
- [ ] Chat state as `StateFlow` extracted from `ChatSession`

### New Kotlin-only feature files (ADR 0070)
- **One-tap model download + device-fit guard (#507, #509, #510)**: `RecommendedModelManifest.kt`, `DeviceFitEvaluator.kt`, `ResumablePackDownloader.kt` (split out from `PackDownloader.kt`), `RecommendedModelDownloadTask.kt` (`StateFlow` + ETA estimator), `RecommendedModelCard.kt` (Compose UI), plus Kotlin JVM tests.
