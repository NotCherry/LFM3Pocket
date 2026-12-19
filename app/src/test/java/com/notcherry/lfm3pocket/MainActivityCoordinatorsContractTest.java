package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Contracts and unit tests for the non-UI coordinators extracted from {@link MainActivity} (#322).
 */
public final class MainActivityCoordinatorsContractTest {
    private static final int MAX_MAIN_ACTIVITY_LINES = 600;

    @Test
    public void mainActivityStaysUnderLineCeilingAndDelegatesToCoordinators() throws Exception {
        Path mainPath = repoRoot().resolve("app/src/main/java/com/notcherry/lfm3pocket/MainActivity.java");
        List<String> lines = Files.readAllLines(mainPath);
        assertTrue("MainActivity.java grew to " + lines.size() + " lines (ceiling " + MAX_MAIN_ACTIVITY_LINES + ")",
                lines.size() <= MAX_MAIN_ACTIVITY_LINES);

        String source = read(mainPath);
        assertTrue(source.contains("ModelImportCoordinator"));
        assertTrue(source.contains("AttachmentImportCoordinator"));
        assertTrue(source.contains("VoiceInputCoordinator"));
        assertTrue(source.contains("ModelDownloadDialogs"));
        assertTrue(source.contains("ToolOutcomePresenter"));
        assertTrue(source.contains("CalendarPickerHelper"));
        assertTrue(source.contains("SettingStepperHelper"));

        assertFalse("Model import I/O belongs in ModelImportCoordinator",
                source.contains("new ModelImporter("));
        assertFalse("Attachment preprocessing belongs in AttachmentImportCoordinator",
                source.contains("ImagePreprocessor.prepare("));
        assertFalse("Document parsing belongs in AttachmentImportCoordinator",
                source.contains("DocumentAttachmentReader.read("));
        assertFalse("CalendarContract queries belong in CalendarPickerHelper",
                source.contains("CalendarContract.Calendars"));
        assertTrue("AttachmentImportCoordinator must run on dedicated ioWorker, never hanami-infer worker",
                source.contains("new AttachmentImportCoordinator.Deps(\n                this, ioWorker"));
        assertTrue("recomputeBusy must include attachmentCoordinator.isImporting()",
                source.contains("attachmentCoordinator.isImporting()"));
        assertTrue("recomputeBusy must include modelImportCoordinator.isBusy()",
                source.contains("modelImportCoordinator.isBusy()"));
    }

    @Test
    public void isContentUriRecognizesContentSchemeOnly() {
        assertTrue(ModelImportCoordinator.isContentUri("content://com.android.externalstorage/doc/1"));
        assertFalse(ModelImportCoordinator.isContentUri("/data/user/0/app/files/models/model.gguf"));
        assertFalse(ModelImportCoordinator.isContentUri("file:///sdcard/model.gguf"));
        assertFalse(ModelImportCoordinator.isContentUri(""));
        assertFalse(ModelImportCoordinator.isContentUri(null));
    }

    @Test
    public void formatMbFormatsMegabytesWithOneDecimalPlace() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.US);
            assertEquals("0.0 MB", ModelDownloadDialogs.formatMb(0L));
            assertEquals("1.0 MB", ModelDownloadDialogs.formatMb(1024L * 1024L));
            assertEquals("2.5 MB", ModelDownloadDialogs.formatMb((long) (2.5 * 1024 * 1024)));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void clampNudgeHandlesValidOutOfRangeAndInvalidInput() {
        assertEquals(1024, SettingStepperHelper.clampNudge("768", 256, 512, 8192));
        assertEquals(8192, SettingStepperHelper.clampNudge("8100", 256, 512, 8192));
        assertEquals(512, SettingStepperHelper.clampNudge("600", -256, 512, 8192));
        assertEquals(768, SettingStepperHelper.clampNudge("not-a-number", 256, 512, 8192));
        assertEquals(512, SettingStepperHelper.clampNudge("", -10, 512, 8192));
        assertEquals(512, SettingStepperHelper.clampNudge(null, -10, 512, 8192));
    }

    @Test
    public void toolOutcomeLabelCoversAllStatusesAndResults() {
        assertEquals(R.string.tool_status_needs_approval, ToolOutcomePresenter.labelResFor("PENDING_CONFIRMATION", null));
        assertEquals(R.string.tool_status_declined, ToolOutcomePresenter.labelResFor("DECLINED", null));
        assertEquals(R.string.tool_status_expired, ToolOutcomePresenter.labelResFor("EXPIRED", null));
        assertEquals(R.string.tool_status_permission_denied, ToolOutcomePresenter.labelResFor("PERMISSION_DENIED", null));
        assertEquals(R.string.tool_status_blocked, ToolOutcomePresenter.labelResFor("UNTRUSTED_SOURCE", null));
        assertEquals(R.string.tool_status_already_resolved, ToolOutcomePresenter.labelResFor("ALREADY_RESOLVED", null));
        assertEquals(R.string.tool_status_no_longer_available, ToolOutcomePresenter.labelResFor("UNKNOWN_PROPOSAL", null));
        assertEquals(R.string.tool_status_unavailable, ToolOutcomePresenter.labelResFor("EXECUTED", null));
        assertEquals(R.string.tool_status_complete, ToolOutcomePresenter.labelResFor("EXECUTED",
                new AndroidActionExecutor.ActionResult(true, "OK", "Done")));
        assertEquals(R.string.tool_status_failed, ToolOutcomePresenter.labelResFor("EXECUTED",
                new AndroidActionExecutor.ActionResult(false, "ERR", "Failed")));

        ToolCoordinator coordinator = new ToolCoordinator(
                req -> new AndroidActionExecutor.ActionResult(true, "EXECUTED", "Done"),
                req -> true, () -> 1_000L);
        ToolRegistry.Request req = new ToolRegistry().parse("{\"tool\":\"show_alarms\",\"arguments\":{}}").request;
        ToolCoordinator.Outcome executed =
                coordinator.propose(req, ToolCoordinator.Source.USER_ACTION);
        assertEquals(R.string.tool_status_complete,
                ToolOutcomePresenter.labelResFor(executed.status, executed.result));
        ToolCoordinator.Outcome blocked =
                coordinator.propose(req, ToolCoordinator.Source.IMAGE);
        assertEquals(R.string.tool_status_blocked,
                ToolOutcomePresenter.labelResFor(blocked.status, blocked.result));
        ToolCoordinator.Outcome missing = coordinator.lookup("missing-id");
        assertEquals(R.string.tool_status_no_longer_available,
                ToolOutcomePresenter.labelResFor(missing.status, missing.result));

        // Declined result sentence is localized, never the English wire copy.
        assertEquals(Integer.valueOf(R.string.tool_result_not_executed),
                ToolOutcomePresenter.resultResFor("DECLINED"));
        assertEquals(null, ToolOutcomePresenter.resultResFor("EXECUTED"));

        assertTrue(ToolOutcomePresenter.shouldShowOpenSettings("PERMISSION_DENIED"));
        assertFalse(ToolOutcomePresenter.shouldShowOpenSettings("PENDING_CONFIRMATION"));
        assertFalse(ToolOutcomePresenter.shouldShowOpenSettings("DECLINED"));
        assertFalse(ToolOutcomePresenter.shouldShowOpenSettings("EXECUTED"));
        assertFalse(ToolOutcomePresenter.shouldShowOpenSettings(null));

        assertTrue(ToolOutcomePresenter.requiresSystemAppSettings(
                "Grant Camera permission in Android app settings to control the flashlight."));
        assertTrue(ToolOutcomePresenter.requiresSystemAppSettings(
                "Grant Calendar permission in Android app settings to read events."));
        assertFalse(ToolOutcomePresenter.requiresSystemAppSettings(
                "Pick a calendar in Settings before changing events."));
        assertFalse(ToolOutcomePresenter.requiresSystemAppSettings(null));
    }

    @Test
    public void chatPanelRendersOpenSettingsActionForPermissionDeniedToolCards() throws Exception {
        String chatPanel = read(repoRoot().resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatPanel.kt"));
        String chatToolCard = read(repoRoot().resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatToolCard.kt"));
        assertTrue("ChatPanel tool card must expose tool_open_settings CTA for permission-denied actions",
                chatToolCard.contains("tool_open_settings"));
        assertTrue("ChatPanel tool card must use localized R.string.open_settings_action label",
                chatToolCard.contains("R.string.open_settings_action"));
        assertTrue("ChatPanel.renderToolCard must retain @JvmOverloads for Java callers",
                java.util.regex.Pattern.compile("@JvmOverloads\\s+(?:@\\w+\\s+)*fun\\s+renderToolCard\\(")
                        .matcher(chatPanel).find());
    }

    private static String read(Path path) throws IOException {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new FileReader(path.toFile()))) {
            String line;
            while ((line = reader.readLine()) != null) text.append(line).append('\n');
        }
        return text.toString();
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.getParent();
        assertNotNull("settings.gradle", dir);
        return dir;
    }

    @Test
    public void timerAndAlarmConsentCopyIsHumanNotRawParameters() {
        assertEquals("5 minutes", ToolCoordinator.humanDuration(300));
        assertEquals("1 minute 15 seconds", ToolCoordinator.humanDuration(75));
        assertEquals("1 hour", ToolCoordinator.humanDuration(3600));
        assertEquals("1 hour 1 minute 1 second", ToolCoordinator.humanDuration(3661));
        assertEquals("0 seconds", ToolCoordinator.humanDuration(0));
        assertEquals("0 seconds", ToolCoordinator.humanDuration(-5));

        ToolRegistry.Request timer = new ToolRegistry().parse(
                "{\"tool\":\"set_timer\",\"arguments\":{\"seconds\":300,\"label\":\"Tea\"}}").request;
        String timerCard = ToolCoordinator.formatForDisplay(timer, "");
        assertTrue(timerCard.contains("Set a timer for 5 minutes?"));
        assertTrue(timerCard.contains("Label: Tea"));
        assertFalse(timerCard.contains("seconds:"));

        ToolRegistry.Request alarm = new ToolRegistry().parse(
                "{\"tool\":\"set_alarm\",\"arguments\":{\"hour\":7,\"minute\":30,\"label\":\"Standup\"}}").request;
        String alarmCard = ToolCoordinator.formatForDisplay(alarm, "");
        assertTrue(alarmCard.contains("Set an alarm for 07:30?"));
        assertTrue(alarmCard.contains("Label: Standup"));
        assertFalse(alarmCard.contains("hour:"));
    }
}
