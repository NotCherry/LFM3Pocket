package com.notcherry.lfm3pocket;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.StringRes;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thin host (batch 56): lifecycle, coordinator wiring, and turn submission
 * stay here; UI construction, pickers, result routing, startup sequencing,
 * conversation actions, and runtime callbacks live in the Main* Kotlin
 * helpers. Fields/methods the helpers touch are package-private, not public.
 */
public final class MainActivity extends androidx.activity.ComponentActivity implements MainActivitySettingsHost {
    public static final String EXTRA_HISTORY_CONVERSATION_ID = "history_conversation_id";
    public static final String EXTRA_HISTORY_TITLE = "history_title";
    public static final String EXTRA_OPEN_SETTINGS = "open_settings";
    /** Section screen to restore after an interface-size / language recreate. */
    public static final String EXTRA_SETTINGS_SECTION_HEADING = "settings_section_heading";
    public static final String EXTRA_DRAFT_TEXT = "draft_text";
    public static final String EXTRA_FRESH_CHAT = "fresh_chat";
    /** Home and other in-app shortcuts that must share {@link #requestNewChat(boolean)}. */
    public static final String EXTRA_REQUEST_NEW_CHAT = "request_new_chat";
    /** System assistant gesture: open the single entry path and start a Hanami voice session. */
    public static final String EXTRA_ASSISTANT_VOICE_SESSION = "assistant_voice_session";
    public static final String EXTRA_SHARED_IMAGE = "shared_image_uri";
    public static final String EXTRA_SHARED_DOCUMENTS = "shared_document_uris";
    /** Bottom-navigation Chat tab: land on chat even if Settings was open. */
    public static final String EXTRA_NAV_OPEN_CHAT = "nav_open_chat";
    /** Starter job tapped on Home/Tasks; runs through the same recipe path as the empty-chat cards. */
    public static final String EXTRA_RECIPE_ID = "recipe_id";
    static final int PICK_MODEL = 42;
    static final int PICK_MMPROJ = 43;
    static final int PICK_PHOTO = 44;
    static final int TAKE_PHOTO = 45;
    static final int REQUEST_AUDIO = 46;
    static final int REQUEST_CAMERA = 47;
    static final int OPEN_MODEL_URI = 48;
    static final int OPEN_MMPROJ_URI = 49;
    static final int PICK_WHISTLE_MODEL = 50;
    static final int REQUEST_READ_CALENDAR = 51;
    static final int REQUEST_POST_NOTIFICATIONS_WHISTLE = 52;
    static final int PICK_DOCUMENT = 53;
    static final int REQUEST_ASSISTANT_ROLE = 54;
    static final int PICK_WORKSPACE_TREE = 55;
    static final int REQUEST_READ_CONTACTS = 56;
    static final int PICK_DRAFT_MODEL = 57;
    static final int PICK_TSTT_MODEL = 58;
    static final int PICK_MIRAGE_MODEL = 59;
    static final int CAMERA_CHAT = 60;

    final MainActivityUiBuilder uiBuilder = new MainActivityUiBuilder(this);
    final MainActivityPickers pickers = new MainActivityPickers(this);
    final MainActivityResultRouter resultRouter = new MainActivityResultRouter(this);
    final MainConversationActions conversationActions = new MainConversationActions(this);
    final MainStartupCoordinator startupCoordinator = new MainStartupCoordinator(this);
    final MainRecipeActions recipeActions = new MainRecipeActions(this);

    ExecutorService worker;
    /** Dedicated non-inference I/O pool for attachments and Settings probes so hanami-infer never stalls. */
    final ExecutorService ioWorker = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "hanami-io");
        t.setDaemon(true);
        return t;
    });
    final Handler mainHandler = new Handler(Looper.getMainLooper());
    ModelRuntime runtime;
    ChatSession session;
    ChatPanel chatPanel;
    HistoryRepository historyRepository;
    String historyConversationId = "default";
    String historyTitle = "Hanami";
    InferenceEngine inferenceEngine;
    boolean modelBusy = false;
    boolean generating = false;
    boolean speaking = false;
    volatile boolean destroyed = false;
    PlaybackController playbackController;
    private float attachedInterfaceScale = InterfaceSize.DEFAULT;
    private String attachedLanguageTag;

    AppearanceSettingsSection appearanceSettings;
    ImageSettingsSection imageSettingsSection;
    InferenceSettingsSection inferenceSettingsSection;
    SearchSettingsSection searchSettingsSection;
    BackgroundSettingsSection backgroundSettingsSection;
    IntegrationsSettingsSection integrationsSettingsSection;
    WorkspaceSettingsSection workspaceSettingsSection;
    ExternalToolsSettingsSection externalToolsSection;
    ChatShellSection chatShellSection;
    ModelImportSettingsSection modelImportSection;
    CrashLogSettingsSection crashLogSettingsSection;
    SettingsNavigationController settingsNavigation;

    ModelImportCoordinator modelImportCoordinator;
    AttachmentImportCoordinator attachmentCoordinator;
    VoiceInputCoordinator voiceCoordinator;
    ModelDownloadDialogs modelDownloadDialogs;
    ToolOutcomePresenter toolOutcomePresenter;
    CalendarPickerHelper calendarPickerHelper;

    boolean foreground;
    boolean cameraRequested;
    String lastAssistantReply = "";
    boolean assistantVoiceSessionLaunchRequested;
    boolean freshChatRequestedFromAssist;

    View settingsHost;
    InferenceSettings inferenceSettings = InferenceSettings.DEFAULT;
    InferenceSettingsStore settingsStore;
    ImageSettings imageSettings = ImageSettings.DEFAULT;
    ImageSettingsStore imageSettingsStore;
    boolean settingsLoaded;
    boolean imageSettingsLoaded;
    boolean settingsOpen;
    Button photoButton, cameraButton, documentButton, cameraChatButton;
    SearchConfig searchConfig = new SearchConfig(SearchProvider.SEARXNG, "", "", false);
    boolean searchEnabled = false;
    String searchEndpoint = "";
    String pendingProjectorTargetModelId = "";
    String voiceUiStatus = "";

    final List<Runnable> pendingResumeRestores = new ArrayList<>();
    String pendingSwitchId;
    String pendingSwitchTitle;

    private final ModelRuntime.Ui viewer = new MainRuntimeViewer(this);

    boolean isBusy() {
        return generating || speaking || modelBusy
                || (runtime != null && (runtime.isLoading() || runtime.isUnloading()))
                || (voiceCoordinator != null && (voiceCoordinator.recordingActive()
                        || voiceCoordinator.playbackActive() || voiceCoordinator.isTranscribing()))
                || (attachmentCoordinator != null && attachmentCoordinator.isImporting())
                || (modelImportCoordinator != null && modelImportCoordinator.isBusy())
                || (inferenceSettingsSection != null && inferenceSettingsSection.isBenchmarkRunning());
    }

    @Override protected void attachBaseContext(Context newBase) {
        attachedInterfaceScale = InterfaceSize.read(newBase);
        attachedLanguageTag = AppLanguage.selectedTag(newBase);
        super.attachBaseContext(AppLanguage.wrap(InterfaceSize.wrap(newBase)));
    }

    @Override protected void onResume() {
        super.onResume();
        InterfaceSize.recreateIfChanged(this, attachedInterfaceScale);
        AppLanguage.recreateIfChanged(this, attachedLanguageTag);
        if (appearanceSettings != null) appearanceSettings.syncControls();
        if (integrationsSettingsSection != null) {
            integrationsSettingsSection.bindDownloadUis();
        }
    }

    @Override protected void onPause() {
        if (integrationsSettingsSection != null) {
            integrationsSettingsSection.unbindDownloadUis();
        }
        super.onPause();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        runtime = ((Lfm3PocketApplication) getApplication()).modelRuntime();
        worker = runtime.worker();
        inferenceEngine = runtime.engine();
        playbackController = runtime.playback();
        historyRepository = new HistoryRepository(HistoryDatabase.get(this));
        adoptConversation(getIntent());
        initCoordinators();
        settingsStore = new InferenceSettingsStore(this);
        imageSettingsStore = new ImageSettingsStore(this);
        buildUi();
        session = runtime.session();
        runtime.attach(viewer);
        updateControls();
        loadStoredSettings();
        restoreModelAndStartupFlow(getIntent());
    }

    private void initCoordinators() {
        Lfm3PocketApplication app = (Lfm3PocketApplication) getApplication();
        attachmentCoordinator = new AttachmentImportCoordinator(new AttachmentImportCoordinator.Deps(
                this, ioWorker, () -> chatPanel, () -> imageSettings, () -> destroyed,
                () -> {}, this::setChatStatus, this::updateControls, app.processingTelemetry()));
        voiceCoordinator = new VoiceInputCoordinator(new VoiceInputCoordinator.Deps(
                this, runtime, playbackController, mainHandler, this::pocketPreferences,
                () -> chatPanel, () -> destroyed, () -> foreground, this::isBusy,
                () -> generating, () -> speaking, () -> settingsLoaded, () -> lastAssistantReply,
                value -> {}, value -> speaking = value, () -> {},
                this::setChatStatus, attachmentCoordinator::onCompletedRecordingAudio,
                this::send, () -> requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, REQUEST_AUDIO),
                this::updateControls));
        modelImportCoordinator = new ModelImportCoordinator(new ModelImportCoordinator.Deps(
                this, runtime, worker, this::pocketPreferences, () -> destroyed,
                this::isBusy, value -> {}, this::setChatStatus, this::updateControls,
                voiceCoordinator::maybeStartPendingAssistantVoiceSession,
                () -> {
                    if (integrationsSettingsSection != null) integrationsSettingsSection.paintSpeechInputControls();
                }));
        modelDownloadDialogs = new ModelDownloadDialogs(new ModelDownloadDialogs.Deps(
                this, this::requestNotificationPermissionForModelDownloadIfNeeded,
                () -> chatShellSection != null, this::setChatStatus,
                () -> {
                    if (integrationsSettingsSection != null) integrationsSettingsSection.paintTinyVocaPackStatus();
                },
                () -> {
                    if (integrationsSettingsSection != null) integrationsSettingsSection.paintSpeechInputControls();
                },
                () -> {
                    if (integrationsSettingsSection != null) integrationsSettingsSection.paintMirageControls();
                }));
        toolOutcomePresenter = new ToolOutcomePresenter(new ToolOutcomePresenter.Deps(
                this, runtime, historyRepository, ioWorker, mainHandler, () -> chatPanel,
                () -> historyConversationId, () -> historyTitle, () -> destroyed));
        calendarPickerHelper = new CalendarPickerHelper(new CalendarPickerHelper.Deps(
                this, () -> requestPermissions(new String[] {
                        Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR },
                        REQUEST_READ_CALENDAR),
                this::setChatStatus,
                () -> {
                    if (integrationsSettingsSection != null) integrationsSettingsSection.refreshCalendarPickerStatus();
                }));
    }

    long modelHandle() { return runtime == null ? 0L : runtime.handle(); }

    @Override public Activity settingsActivity() { return this; }

    @Override public int dp(int n) { return (int) (n * getResources().getDisplayMetrics().density + 0.5f); }

    @Override public boolean isHostFinishing() { return destroyed; }

    @Override public Handler settingsMainHandler() { return mainHandler; }

    @Override public void prepareSettingsRecreateForInterfaceSize() {
        if (getIntent() != null) {
            getIntent().putExtra(EXTRA_OPEN_SETTINGS, true);
            String heading = settingsNavigation == null
                    ? null : settingsNavigation.openSectionHeading();
            if (heading != null) {
                getIntent().putExtra(EXTRA_SETTINGS_SECTION_HEADING, heading);
            }
        }
        settingsOpen = true;
        recreate();
    }

    void setChatStatus(CharSequence message) {
        if (chatShellSection != null) chatShellSection.setChatStatus(message);
    }

    void setChatStatus(@StringRes int resId) {
        setChatStatus(getString(resId));
    }

    void setChatStatus(@StringRes int resId, Object... formatArgs) {
        setChatStatus(getString(resId, formatArgs));
    }

    CharSequence currentChatStatus() {
        return chatShellSection == null ? "" : chatShellSection.chatStatusText();
    }

    @Override public EditText addSettingInput(LinearLayout form, String title, String hint, int value, int id,
            int step, int min, int max) {
        return SettingStepperHelper.addSettingInput(this, form, title, hint, value, id, step, min, max);
    }

    @Override public TextView label(String s, int sp, int color) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(sp);
        v.setTextColor(color);
        // Flexible wrapping: large font scales must never clip settings copy.
        v.setSingleLine(false);
        v.setMaxLines(Integer.MAX_VALUE);
        v.setHorizontallyScrolling(false);
        return v;
    }

    @Override public Button button(String title) {
        Button b = new Button(this);
        b.setText(title);
        b.setAllCaps(false);
        return b;
    }

    void onChatPanelRetryTurn(String turnId) {
        if (isBusy() || modelHandle() == 0L || runtime.isUnloading() || !settingsLoaded) return;
        runtime.noteSubmission("retry", inferenceSettings.maxTokens);
        if (runtime.retryInterrupted(turnId)) {
            session = runtime.session();
            attachmentCoordinator.clearPendingForRetry();
            generating = true;
            updateControls();
        }
    }

    void requestCompact() {
        if (isBusy() || generating || speaking || voiceCoordinator.recordingActive()
                || voiceCoordinator.playbackActive() || modelHandle() == 0L || runtime.isUnloading() || !settingsLoaded) {
            if (modelHandle() == 0L) setChatStatus(getString(R.string.status_no_model_loaded_short));
            return;
        }
        session = runtime.session();
        boolean started = runtime.requestCompact();
        if (!started && session != null) {
            // Session emits a specific status when it cannot compact yet.
            ChatSnapshot compactSnapshot = session.snapshot();
            if (compactSnapshot != null && chatPanel != null) {
                chatPanel.renderSnapshot(compactSnapshot);
            }
        } else if (started) {
            generating = true;
            updateControls();
        }
    }

    // --- Delegates to the Main* Kotlin helpers (batch 56 thin host) ---

    void buildUi() { uiBuilder.buildUi(); }

    void setSettingsOpen(boolean open) { uiBuilder.setSettingsOpen(open); }

    void updateControls() { uiBuilder.updateControls(); }

    void syncInlineSettingsFields() { uiBuilder.syncInlineSettingsFields(); }

    void syncBackgroundControls() { uiBuilder.syncBackgroundControls(); }

    void showInferenceSettings() { uiBuilder.showInferenceSettings(); }

    void showSearchSettings() { uiBuilder.showSearchSettings(); }

    void pickPhoto() { pickers.pickPhoto(); }

    void takePhoto() { pickers.takePhoto(); }

    void launchCameraCapture() { pickers.launchCameraCapture(); }

    void openCameraChat() { pickers.openCameraChat(); }

    /** Camera chat send (#583 PR3): queue the scene slice, then the normal send path. */
    void sendCameraChat(String question, String sceneSlice, boolean voice) {
        session = runtime.session();
        if (session != null) session.setPendingSceneSlice(sceneSlice);
        if (voice) {
            voiceCoordinator.onRecordClicked();
        } else {
            send(question == null ? "" : question);
        }
    }

    /** Camera action chip (#583 PR3): tainted Source.IMAGE onto the approval card. */
    void proposeCameraAction(ToolRegistry.Request request) {
        ToolCoordinator.Outcome outcome = ((Lfm3PocketApplication) getApplication())
                .toolCoordinator().proposeTainted(request, ToolCoordinator.Source.IMAGE);
        presentToolOutcome(request, outcome);
    }

    void pickDocument() { pickers.pickDocument(); }

    void pickModel() { pickers.pickModel(); }

    void pickMmproj() { pickers.pickMmproj(); }

    void pickModel(int requestCode) { pickers.pickModel(requestCode); }

    void pickExternalModel(int requestCode) { pickers.pickExternalModel(requestCode); }

    void pickWhistleModel() { pickers.pickWhistleModel(); }

    void pickMirageModel() { pickers.pickMirageModel(); }

    void pickTsttModel() { pickers.pickTsttModel(); }

    void pickWorkspaceFolder() { pickers.pickWorkspaceFolder(); }

    void startVoiceCapture() { voiceCoordinator.startVoiceCapture(); }

    void requestNotificationPermissionForModelDownloadIfNeeded() {
        pickers.requestNotificationPermissionForModelDownloadIfNeeded();
    }

    void loadStoredSettings() { startupCoordinator.loadStoredSettings(); }

    void restoreModelAndStartupFlow(Intent intent) { startupCoordinator.restoreModelAndStartupFlow(intent); }

    void scheduleResumeRestores(String resumeId) { startupCoordinator.scheduleResumeRestores(resumeId); }

    void cancelPendingResumeRestores() { startupCoordinator.cancelPendingResumeRestores(); }

    void adoptConversation(Intent intent) { startupCoordinator.adoptConversation(intent); }

    void confirmSwitchConversation() { startupCoordinator.confirmSwitchConversation(); }

    boolean shouldDeferNewChat(Intent intent) { return conversationActions.shouldDeferNewChat(intent); }

    void handlePendingNewChatRequests(Intent intent) {
        conversationActions.handlePendingNewChatRequests(intent);
    }

    void consumeAssistantVoiceSessionIntent(Intent intent) {
        conversationActions.consumeAssistantVoiceSessionIntent(intent);
    }

    void onChatPanelNewChat() { conversationActions.onChatPanelNewChat(); }

    void requestNewChat(boolean fromSystemAssist) { conversationActions.requestNewChat(fromSystemAssist); }

    void applyDraft(Intent intent) { conversationActions.applyDraft(intent); }

    String pendingMediaPathForTest() { return attachmentCoordinator.pendingMediaPathForTest(); }

    String[] pendingMediaPathsForTest() { return attachmentCoordinator.pendingMediaPathsForTest(); }

    /** Instrumentation seam: submit through the same path as the Send button without IME/focus races. */
    void sendForTest(String text) { send(text == null ? "" : text); }
    void setImeVisibleForTest(boolean visible) { if (chatShellSection != null) chatShellSection.setImeVisible(visible); }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        resultRouter.onRequestPermissionsResult(requestCode, grantResults);
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
    }

    @Override protected void onStop() {
        foreground = false;
        if (voiceCoordinator != null) voiceCoordinator.onStop();
        super.onStop();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        resultRouter.onActivityResult(code, result, data);
    }

    void stopActiveWork() {
        if (voiceCoordinator.stopActiveWorkIfHandling()) return;
        if (attachmentCoordinator.cancelImportIfActive()) return;
        if (voiceCoordinator.playbackActive()) {
            playbackController.stop();
        } else if (speaking) {
            runtime.stopSpeech();
        } else if (!modelImportCoordinator.cancelImportIfActive()) {
            runtime.stopTurn();
        }
    }

    /** Presents a validated coordinator result in the conversation and keeps authorization in the coordinator. */
    public void presentToolOutcome(ToolCoordinator.Outcome outcome) {
        toolOutcomePresenter.present(outcome);
    }

    /** Includes the request because immediate safe actions have no confirmation proposal to carry it. */
    public void presentToolOutcome(ToolRegistry.Request request, ToolCoordinator.Outcome outcome) {
        toolOutcomePresenter.present(request, outcome);
    }

    boolean send(String text) {
        if (isBusy() || modelHandle() == 0L || runtime.isUnloading() || !settingsLoaded) return false;
        if (!runtime.acceptsTurn()) {
            setChatStatus(getString(R.string.status_phone_too_warm));
            return false;
        }
        runtime.noteSubmission(text, inferenceSettings.maxTokens);
        session = runtime.session();
        List<ChatSession.Attachment> attachments = attachmentCoordinator.buildPendingAttachments();
        if (session.submit(text, attachments, searchEnabled, searchEndpoint, inferenceSettings.maxTokens)) {
            attachmentCoordinator.clearPendingAfterSubmit();
            return true;
        }
        return false;
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        adoptConversation(intent);
        if (pendingSwitchId != null) confirmSwitchConversation();
        if (intent != null && intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) setSettingsOpen(true);
        if (intent != null && intent.getBooleanExtra(EXTRA_NAV_OPEN_CHAT, false)) {
            intent.removeExtra(EXTRA_NAV_OPEN_CHAT);
            setSettingsOpen(false);
        }
        recipeActions.handleIntent(intent);
        consumeAssistantVoiceSessionIntent(intent);
        handlePendingNewChatRequests(intent);
        applyDraft(intent);
        voiceCoordinator.maybeStartPendingAssistantVoiceSession();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (runtime != null) runtime.detach(viewer);
        if (attachmentCoordinator != null) {
            attachmentCoordinator.cancelPendingImportSilently();
            attachmentCoordinator.clearAndDeletePending(false);
        }
        if (settingsStore != null) settingsStore.close();
        if (imageSettingsStore != null) imageSettingsStore.close();
        if (appearanceSettings != null) appearanceSettings.dispose();
        if (crashLogSettingsSection != null) crashLogSettingsSection.dispose();
        if (searchSettingsSection != null) searchSettingsSection.dispose();
        mainHandler.removeCallbacksAndMessages(null);
        if (modelImportCoordinator != null) modelImportCoordinator.cancelOnDestroy();
        if (voiceCoordinator != null) voiceCoordinator.onDestroy();
        ioWorker.shutdownNow();
        if (runtime != null && isFinishing() && !isChangingConfigurations()) runtime.onChatFinished();
        super.onDestroy();
    }

    /**
     * The shared model and conversation file. {@code getPreferences} would name
     * that file from the install id and miss the seeded {@code MainActivity} file.
     */
    SharedPreferences pocketPreferences() {
        return getSharedPreferences(RuntimePreferences.FILE, MODE_PRIVATE);
    }
}
