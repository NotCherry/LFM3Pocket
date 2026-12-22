package com.notcherry.lfm3pocket

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import com.notcherry.lfm3pocket.telemetry.LocalTelemetryHub
import com.notcherry.lfm3pocket.telemetry.OptInTelemetryController
import java.io.File
import java.time.ZonedDateTime
import java.util.Arrays
import java.util.LinkedHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.function.LongSupplier
import java.util.function.Predicate

/**
 * Per-process dependency factory. Instrumentation can install a test subclass
 * of Application to supply fake engines; release builds always use native JNI.
 */
// Mechanical conversion (ADR 0070): factory surface and policy branching preserved as-is.
@Suppress(
    "TooManyFunctions",
    "LongMethod",
    "CyclomaticComplexMethod",
    "ComplexCondition",
    "ReturnCount",
    "NestedBlockDepth",
    "TooGenericExceptionCaught",
    "SwallowedException",
    "EmptyFunctionBlock",
)
open class Lfm3PocketApplication : Application() {
    private val diagnosticsState = LocalDiagnostics(LongSupplier { SystemClock.elapsedRealtime() })
    private val processingTelemetryState = ProcessingTelemetry()
    private var modelRuntimeInstance: ModelRuntime? = null
    private var externalModelsInstance: ExternalModelStore? = null
    private var startedActivities = 0
    private var inferenceEngineInstance: InferenceEngine? = null
    private var actionExecutorInstance: AndroidActionExecutor? = null
    private var toolCoordinatorInstance: ToolCoordinator? = null
    private var messageDraftStoreInstance: MessageDraftStore? = null
    private var customShortcutStoreInstance: CustomShortcutStore? = null
    private var mcpToolProviderInstance: McpToolProvider? = null
    private var reflexStoreInstance: ReflexStore? = null
    private var toolIoExecutorInstance: ExecutorService? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(AppLanguage.wrap(base))
    }

    override fun onCreate() {
        super.onCreate()
        LocalTelemetryHub.init(this)
        OptInTelemetryController.init(this)
        CrashLog.install(this)
        HanamiNotifications.ensureChannels(this)
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    val wasBackground = startedActivities == 0
                    startedActivities++
                    if (wasBackground) {
                        LocalTelemetryHub.onForegroundChanged(true)
                        modelRuntimeInstance?.onAppForegrounded()
                    }
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivities = maxOf(0, startedActivities - 1)
                    if (startedActivities == 0 && !activity.isChangingConfigurations) {
                        LocalTelemetryHub.onForegroundChanged(false)
                        modelRuntimeInstance?.onAppBackgrounded()
                    }
                }

                override fun onActivityCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) {}

                override fun onActivityResumed(activity: Activity) {}

                override fun onActivityPaused(activity: Activity) {}

                override fun onActivitySaveInstanceState(
                    activity: Activity,
                    outState: Bundle,
                ) {}

                override fun onActivityDestroyed(activity: Activity) {}
            },
        )
        // No activity/import worker exists yet: discard remnants of a killed import off the main thread.
        toolIoExecutor().execute {
            try {
                CrashLog.captureExitInfo(this)
                val partials =
                    File(filesDir, "models")
                        .listFiles { _, name -> name.endsWith(".partial") }
                if (partials != null) {
                    for (partial in partials) partial.delete()
                }
                HistoryMediaCleanup.deleteTemporaryAttachments(this)
            } catch (_: Throwable) {
                // Startup housekeeping must never crash the process.
            }
        }
        // ModelRuntime schedules Room history recovery on its serialized worker
        // before accepting turns; do not race it from an independent startup executor.
    }

    /** Activities currently started; used to decide when a reply-ready notification is needed. */
    fun startedActivityCount(): Int = startedActivities

    fun diagnostics(): LocalDiagnostics = diagnosticsState

    fun processingTelemetry(): ProcessingTelemetry = processingTelemetryState

    @Synchronized
    fun externalModels(): ExternalModelStore = externalModelsInstance ?: ExternalModelStore(this).also { externalModelsInstance = it }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val runtime = Runtime.getRuntime()
        val usedMb = maxOf(0L, (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L))
        diagnosticsState.record(LocalDiagnostics.Kind.MEMORY, 0L, "trim=$level,usedMb=$usedMb")
        LocalTelemetryHub.recordTrimMemory(level, usedMb)
        modelRuntimeInstance?.onTrimMemory(level)
        toolIoExecutor().execute {
            try {
                diagnosticsState.writeTo(File(filesDir, "diagnostics.ndjson"))
            } catch (_: Throwable) {
                // Diagnostics must never break the process under memory pressure.
            }
        }
    }

    /** Shared background I/O pool for off-main-thread tool confirmation approvals (never inference worker). */
    @Synchronized
    fun toolIoExecutor(): ExecutorService =
        toolIoExecutorInstance ?: Executors
            .newFixedThreadPool(2) { runnable ->
                Thread(runnable, "hanami-tool-io").apply { isDaemon = true }
            }.also { toolIoExecutorInstance = it }

    @Synchronized
    fun messageDraftStore(): MessageDraftStore = messageDraftStoreInstance ?: MessageDraftStore().also { messageDraftStoreInstance = it }

    @Synchronized
    fun customShortcutStore(): CustomShortcutStore =
        customShortcutStoreInstance ?: CustomShortcutStore(
            { RuntimePreferences(this).customShortcutsJson() },
            { json -> RuntimePreferences(this).setCustomShortcutsJson(json) },
            { renderedUri, optionalPkg ->
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(renderedUri))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // UriLauncher declares a non-null package, but Java callers could pass null;
                // keep the original null/trim guard (Java trim cuts chars <= ' ' only).
                val pkg: String? = optionalPkg
                val trimmedPkg = pkg?.trim { it <= ' ' }
                if (!trimmedPkg.isNullOrEmpty()) {
                    intent.setPackage(trimmedPkg)
                }
                startActivity(intent)
            },
        ).also { customShortcutStoreInstance = it }

    @Synchronized
    fun mcpToolProvider(): McpToolProvider =
        mcpToolProviderInstance ?: McpToolProvider(
            { RuntimePreferences(this).mcpServersJson() },
            { json -> RuntimePreferences(this).setMcpServersJson(json) },
        ).also { mcpToolProviderInstance = it }

    fun externalToolProviders(): List<ExternalToolProvider> = Arrays.asList(customShortcutStore(), mcpToolProvider())

    @Synchronized
    fun reflexStore(): ReflexStore =
        reflexStoreInstance ?: ReflexStore(
            { RuntimePreferences(this).reflexJson() },
            { json -> RuntimePreferences(this).setReflexJson(json) },
        ).also { reflexStoreInstance = it }

    @Synchronized
    fun toolCoordinator(): ToolCoordinator =
        toolCoordinatorInstance ?: ToolCoordinator(
            createToolHandler(),
            createToolPermissionPolicy(),
            createToolClock(),
        ).also {
            it.reflexObserver = ReflexObserver(reflexStore())
            toolCoordinatorInstance = it
        }

    protected open fun createToolHandler(): ToolCoordinator.Handler =
        ToolCoordinator.Handler { request ->
            if (request is ToolRegistry.ExternalToolRequest) {
                for (provider in externalToolProviders()) {
                    if (provider.supportsTool(request.externalWireName)) {
                        return@Handler provider.execute(request.externalWireName, request.arguments)
                    }
                }
                return@Handler AndroidActionExecutor.ActionResult(
                    false,
                    "UNKNOWN_TOOL",
                    "This external tool is no longer configured.",
                )
            }
            if (request !is ToolRegistry.FlashlightRequest &&
                request !is ToolRegistry.VolumeRequest &&
                request !is ToolRegistry.TimerRequest &&
                request !is ToolRegistry.AlarmRequest &&
                request !is ToolRegistry.ReminderRequest &&
                request !is ToolRegistry.ShowAlarmsRequest &&
                request !is ToolRegistry.ApplicationRequest &&
                request !is ToolRegistry.SettingsRequest &&
                request !is ToolRegistry.TextRequest &&
                request !is ToolRegistry.CurrentTimeRequest &&
                request !is ToolRegistry.CalculatorRequest &&
                request !is ToolRegistry.UnitConvertRequest &&
                request !is ToolRegistry.WeatherRequest &&
                request !is ToolRegistry.ListNotificationsRequest &&
                request !is ToolRegistry.DraftMessageRequest &&
                request !is ToolRegistry.SendMessageRequest &&
                request !is ToolRegistry.ListEventsRequest &&
                request !is ToolRegistry.CreateEventRequest &&
                request !is ToolRegistry.UpdateEventRequest &&
                request !is ToolRegistry.DeleteEventRequest &&
                request !is ToolRegistry.WebSearchRequest &&
                request !is ToolRegistry.FsListRequest &&
                request !is ToolRegistry.FsSearchRequest &&
                request !is ToolRegistry.FsReadRequest &&
                request !is ToolRegistry.FsWriteRequest &&
                request !is ToolRegistry.NoteCreateRequest &&
                request !is ToolRegistry.FsAppendRequest &&
                request !is ToolRegistry.FsEditRequest &&
                request !is ToolRegistry.FsDeleteRequest &&
                request !is ToolRegistry.LookupContactRequest
            ) {
                return@Handler AndroidActionExecutor.ActionResult(
                    false,
                    "NOT_IMPLEMENTED",
                    "This Android tool is not enabled yet",
                )
            }
            val arguments = LinkedHashMap<String, String>()
            for ((key, value) in request.arguments) {
                if (value is List<*>) {
                    arguments[key] = joinDays(value)
                } else {
                    // String.valueOf semantics: a null value renders as "null".
                    arguments[key] = java.lang.String.valueOf(value)
                }
            }
            actionExecutor().execute(request.tool.wireName, arguments)
        }

    private fun joinDays(values: List<*>): String {
        val out = StringBuilder()
        for (value in values) {
            if (out.isNotEmpty()) out.append(',')
            out.append(value)
        }
        return out.toString()
    }

    protected open fun createToolPermissionCheck(): Predicate<ToolRegistry.Request> =
        Predicate { request -> createToolPermissionPolicy().allowed(request) }

    protected open fun createToolPermissionPolicy(): ToolCoordinator.PermissionPolicy =
        object : ToolCoordinator.PermissionPolicy {
            override fun allowed(request: ToolRegistry.Request?): Boolean {
                if (request == null) return false
                if (request.tool == ToolRegistry.Tool.FLASHLIGHT) {
                    return checkSelfPermission(Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                }
                if (request.tool == ToolRegistry.Tool.WEATHER) {
                    return RuntimePreferences(this@Lfm3PocketApplication).networkToolsEnabled()
                }
                if (request.tool == ToolRegistry.Tool.WEB_SEARCH) {
                    val prefs = RuntimePreferences(this@Lfm3PocketApplication).raw()
                    return SearchConfig.fromPreferences(prefs).isReady()
                }
                if (request.tool == ToolRegistry.Tool.LIST_NOTIFICATIONS) {
                    // Policy is enforced in the executor so callers get specific, testable error states.
                    return true
                }
                if (request.tool == ToolRegistry.Tool.REMINDER) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                            PackageManager.PERMISSION_GRANTED
                    }
                    return true
                }
                if (request.tool == ToolRegistry.Tool.LIST_EVENTS) {
                    return checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
                        PackageManager.PERMISSION_GRANTED
                }
                if (request.tool == ToolRegistry.Tool.CREATE_EVENT ||
                    request.tool == ToolRegistry.Tool.UPDATE_EVENT ||
                    request.tool == ToolRegistry.Tool.DELETE_EVENT
                ) {
                    if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        return false
                    }
                    val picked = RuntimePreferences(this@Lfm3PocketApplication).calendarWriteId()
                    if (picked.trim { it <= ' ' }.isEmpty()) return false
                    if (request is ToolRegistry.CreateEventRequest) {
                        val target: String? = request.calendarId
                        val trimmedTarget = target?.trim { it <= ' ' } ?: ""
                        return trimmedTarget.isEmpty() || picked.trim { it <= ' ' } == trimmedTarget
                    }
                    return true
                }
                if (request.tool == ToolRegistry.Tool.FS_LIST ||
                    request.tool == ToolRegistry.Tool.FS_SEARCH ||
                    request.tool == ToolRegistry.Tool.FS_READ ||
                    request.tool == ToolRegistry.Tool.NOTE_CREATE ||
                    request.tool == ToolRegistry.Tool.FS_WRITE ||
                    request.tool == ToolRegistry.Tool.FS_APPEND ||
                    request.tool == ToolRegistry.Tool.FS_EDIT ||
                    request.tool == ToolRegistry.Tool.FS_DELETE
                ) {
                    val uri = RuntimePreferences(this@Lfm3PocketApplication).workspaceTreeUri()
                    return uri.trim { it <= ' ' }.isNotEmpty()
                }
                if (request.tool == ToolRegistry.Tool.LOOKUP_CONTACT) {
                    return checkSelfPermission(Manifest.permission.READ_CONTACTS) ==
                        PackageManager.PERMISSION_GRANTED
                }
                if (request is ToolRegistry.ExternalToolRequest) {
                    val wire = request.externalWireName
                    for (provider in externalToolProviders()) {
                        if (provider.supportsTool(wire)) return true
                    }
                    return false
                }
                return true
            }

            override fun denialMessage(request: ToolRegistry.Request?): String? {
                if (request == null) return "Required permission or policy is unavailable."
                if (request.tool == ToolRegistry.Tool.WEB_SEARCH) {
                    return "Configure a web search provider and enable Web search in Settings."
                }
                if (request.tool == ToolRegistry.Tool.FS_LIST ||
                    request.tool == ToolRegistry.Tool.FS_SEARCH ||
                    request.tool == ToolRegistry.Tool.FS_READ ||
                    request.tool == ToolRegistry.Tool.NOTE_CREATE ||
                    request.tool == ToolRegistry.Tool.FS_WRITE ||
                    request.tool == ToolRegistry.Tool.FS_APPEND ||
                    request.tool == ToolRegistry.Tool.FS_EDIT ||
                    request.tool == ToolRegistry.Tool.FS_DELETE
                ) {
                    return "Pick a Local Workspace folder in Settings before accessing files or notes."
                }
                if (request.tool == ToolRegistry.Tool.LOOKUP_CONTACT) {
                    return "Grant Contacts permission in Settings → External Tools & Shortcuts."
                }
                if (request.tool == ToolRegistry.Tool.REMINDER) {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        return "Grant notification permission in Android app settings to schedule reminders."
                    }
                }
                if (request.tool == ToolRegistry.Tool.LIST_EVENTS) {
                    if (checkSelfPermission(Manifest.permission.READ_CALENDAR) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        return "Grant Calendar permission in Android app settings to read events."
                    }
                }
                if (request.tool == ToolRegistry.Tool.CREATE_EVENT ||
                    request.tool == ToolRegistry.Tool.UPDATE_EVENT ||
                    request.tool == ToolRegistry.Tool.DELETE_EVENT
                ) {
                    if (checkSelfPermission(Manifest.permission.WRITE_CALENDAR) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        return "Grant Calendar write permission in Settings → Calendar before changing events."
                    }
                    val picked = RuntimePreferences(this@Lfm3PocketApplication).calendarWriteId()
                    if (picked.trim { it <= ' ' }.isEmpty()) {
                        return "Pick a calendar in Settings before changing events."
                    }
                    if (request is ToolRegistry.CreateEventRequest) {
                        val target: String? = request.calendarId
                        val trimmedTarget = target?.trim { it <= ' ' } ?: ""
                        if (trimmedTarget.isNotEmpty() && picked.trim { it <= ' ' } != trimmedTarget) {
                            return "Pick the same calendar in Settings before creating events."
                        }
                    }
                }
                return null
            }
        }

    protected open fun createToolClock(): LongSupplier = LongSupplier { SystemClock.elapsedRealtime() }

    @Synchronized
    fun inferenceEngine(): InferenceEngine = inferenceEngineInstance ?: createInferenceEngine().also { inferenceEngineInstance = it }

    @Synchronized
    fun actionExecutor(): AndroidActionExecutor = actionExecutorInstance ?: createActionExecutor().also { actionExecutorInstance = it }

    @Synchronized
    fun modelRuntime(): ModelRuntime = modelRuntimeInstance ?: ModelRuntime(this).also { modelRuntimeInstance = it }

    /** Already-built runtime, or null when chat has not created one. Used by instrumentation resets. */
    fun existingRuntime(): ModelRuntime? = modelRuntimeInstance

    @Throws(Exception::class)
    fun newRecordingSource(): RecordingController.Source = createRecordingSource()

    fun newPlaybackTrackFactory(): PlaybackController.Factory = createPlaybackTrackFactory()

    open fun hasMicrophonePermission(): Boolean = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @Throws(Exception::class)
    protected open fun createRecordingSource(): RecordingController.Source = AndroidMicrophone()

    protected open fun createPlaybackTrackFactory(): PlaybackController.Factory = PlaybackController.Factory { AndroidSpeechTrack() }

    protected open fun createInferenceEngine(): InferenceEngine = NativeInferenceEngine(File(cacheDir, "hanami-opencl-cache"))

    protected open fun createCalendarGateway(): CalendarGateway =
        AndroidCalendarGateway(
            this,
            { RuntimePreferences(this@Lfm3PocketApplication).calendarWriteId() },
        )

    protected open fun createWorkspaceGateway(): WorkspaceGateway? {
        val uri = RuntimePreferences(this).workspaceTreeUri()
        if (uri.trim { it <= ' ' }.isEmpty()) return null
        return AndroidWorkspaceGateway(this, Uri.parse(uri))
    }

    protected open fun createActionExecutor(): AndroidActionExecutor {
        val controller =
            FlashlightController(
                AndroidFlashlightCamera(this),
                { checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED },
            )
        val flashlight = FlashlightActionExecutor(controller)
        val volume = VolumeActionExecutor(VolumeController(AndroidAudioVolume(this)))
        val timer = TimerActionExecutor(TimerController(AndroidClockTimer(this)))
        val alarm = AlarmActionExecutor(AlarmController(AndroidClockAlarm(this)))
        val reminder = ReminderActionExecutor(WorkManagerReminderScheduler(this))
        val application =
            ApplicationActionExecutor(
                InstalledAppController(AndroidInstalledAppLauncher(this)),
            )
        val settings = SettingsActionExecutor(SettingsPageController(AndroidSettingsLauncher(this)))
        val textActions = AndroidTextActions(this)
        val text = ClipboardShareActionExecutor(TextActionController(textActions, textActions))
        val builtins =
            BuiltinToolsExecutor(
                { RuntimePreferences(this).networkToolsEnabled() },
                OpenMeteoWeather.httpTransport(),
                { SearchConfig.fromPreferences(RuntimePreferences(this).raw()) },
                { config, query, timeRange -> WebSearch.search(config, query, timeRange) },
            )
        val notifications =
            NotificationListActionExecutor(
                { RuntimePreferences(this) },
                { HanamiNotificationListenerService.snapshotOrNull() },
                { HanamiNotificationListenerService.isSystemEnabled(this) },
                { AndroidPermissionGate.isNotificationListenerComponentDeclared(this) },
            )
        val mc = MessageActionController(messageDraftStore(), AndroidMessageActions(this))
        val message = MessageActionExecutor(mc)
        val calendar = CalendarActionExecutor(createCalendarGateway())
        val workspace =
            WorkspaceActionExecutor(
                {
                    val uri = RuntimePreferences(this).workspaceTreeUri()
                    uri.trim { it <= ' ' }.isNotEmpty()
                },
                { createWorkspaceGateway() },
                { ZonedDateTime.now() },
                { RuntimePreferences(this).workspaceLabel() },
            )
        val contacts =
            ContactsActionExecutor(
                { checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED },
                AndroidContactsGateway(this),
            )
        return AndroidToolsExecutor(
            flashlight,
            volume,
            timer,
            alarm,
            application,
            settings,
            text,
            builtins,
            notifications,
            reminder,
            message,
            calendar,
            workspace,
            contacts,
        )
    }
}
