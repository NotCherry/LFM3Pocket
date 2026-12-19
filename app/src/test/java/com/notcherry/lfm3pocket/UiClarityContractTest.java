package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Contract tests for chat top-bar cleanup, checkbox-only web search toggle,
 * and explicit auto-loading feedback in chat and Settings model controls.
 */
public final class UiClarityContractTest {
    @Test
    public void chatTopBarOmitsSunGearSettingsButton() throws Exception {
        Path root = repoRoot();
        String chatShell = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatShellSection.kt"));
        assertFalse("Sun/gear top-bar settings button must be removed", chatShell.contains("R.id.settings_open"));
        assertFalse("Sun/gear drawable must not be referenced", chatShell.contains("ic_still_gear"));
        assertTrue("Overflow menu must remain for Settings access", chatShell.contains("R.id.chat_overflow"));
        assertFalse("Unused ic_still_gear drawable must be removed",
                Files.exists(root.resolve("app/src/main/res/drawable/ic_still_gear.xml")));
    }

    @Test
    public void searchSettingsUsesCheckboxWithoutRedundantToggleButton() throws Exception {
        Path root = repoRoot();
        String searchSection = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/SearchSettingsSection.kt"));
        assertTrue("Web search checkbox must remain", searchSection.contains("R.id.search_enabled"));
        assertTrue("Test search button must remain", searchSection.contains("R.id.search_test"));
        assertFalse("Redundant web_search toggle button must be removed", searchSection.contains("R.id.web_search"));
        assertFalse("Redundant web_search_on/off button copy must be removed",
                searchSection.contains("R.string.web_search_on") || searchSection.contains("R.string.web_search_off"));
    }

    @Test
    public void autoLoadingUiIsExposedInChatAndModelManager() throws Exception {
        Path root = repoRoot();
        // Empty-state model cards live in EmptyConversationCards.kt since starter jobs.
        String chatTurnList = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/EmptyConversationCards.kt"));
        assertTrue("Empty chat must show auto-loading state", chatTurnList.contains("chat_empty_loading_model"));
        assertFalse("Dead disabled loading button must stay removed", chatTurnList.contains("chat_empty_loading_button"));
        assertTrue("Auto-loading card must use dedicated title string", chatTurnList.contains("R.string.chat_empty_loading_model_title"));

        // Composer pill (incl. Send) lives in ChatComposer.kt since batch 2.
        String chatComposer = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatComposer.kt"));
        String chatPanelStrips = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatPanelStrips.kt"));
        assertTrue("Non-empty chat must show loading banner", chatPanelStrips.contains("chat_model_loading_banner"));
        assertTrue("Send button must show loading_short while model is loading", chatComposer.contains("R.string.loading_short"));

        String modelManager = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ModelManagerPanel.kt"));
        assertTrue("ModelManagerPanel must show auto-loading status", modelManager.contains("R.string.model_auto_loading_status"));
        assertTrue("ModelManagerPanel Load button must show loading_model while loading", modelManager.contains("R.string.loading_model"));
        assertTrue("ModelManagerPanel Unload button must explain why it is disabled while loading",
                modelManager.contains("R.string.unload_model_loading"));
        assertTrue("ModelManagerPanel must expose startup default mode selector",
                modelManager.contains("R.string.startup_mode_pinned") && modelManager.contains("R.string.startup_mode_last_loaded"));
        assertTrue("ModelManagerPanel must expose saved models and projectors sections",
                modelManager.contains("R.string.saved_models_heading") && modelManager.contains("R.string.saved_projectors_heading"));

        String enStrings = read(root.resolve("app/src/main/res/values/strings.xml"));
        String plStrings = read(root.resolve("app/src/main/res/values-pl/strings.xml"));
        String[] requiredKeys = {
                "chat_empty_loading_model_title",
                "chat_empty_loading_model_body",
                "model_auto_loading_status",
                "model_unloading_status",
                "unloading_model",
                "unload_model_loading",
                "loading_short",
                "model_status_loaded",
                "model_status_unloaded",
                "model_status_failed",
                "model_badge_loaded",
                "model_badge_default",
                "model_badge_auto_matched",
                "model_source_link",
                "model_source_copy",
                "model_modality_text",
                "model_modality_vision",
                "model_modality_audio",
                "model_modality_omni",
                "startup_default_heading",
                "startup_default_summary",
                "startup_default_none",
                "startup_mode_pinned",
                "startup_mode_last_loaded",
                "saved_models_heading",
                "saved_models_heading_with_size",
                "saved_projectors_heading",
                "switch_model_menu",
                "model_switcher_title",
                "model_switcher_manage",
                "projector_picker_title",
                "projector_picker_none",
                "remove_model_title",
                "remove_projector_title",
        };
        for (String key : requiredKeys) {
            String attr = "name=\"" + key + "\"";
            assertTrue("Missing EN string: " + key, enStrings.contains(attr));
            assertTrue("Missing PL string: " + key, plStrings.contains(attr));
        }
    }

    @Test
    public void quietChatDockAndSettingsScreensExposeStableIdsAndLocalizedCopy() throws Exception {
        Path root = repoRoot();
        String ids = read(root.resolve("app/src/main/res/values/ids.xml"));
        String[] requiredIds = {
                "chat_attach_toggle",
                "chat_attach_tray",
                "settings_group_normal",
                "settings_group_advanced",
                "settings_normal_group",
                "settings_advanced_group",
                "settings_back",
                "settings_search_input",
        };
        for (String id : requiredIds) {
            assertTrue("Missing stable ID in ids.xml: " + id, ids.contains("name=\"" + id + "\""));
        }

        // Attach/voice are thin icons in the composer pill, not a dock below it.
        String chatComposer = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatComposer.kt"));
        assertTrue("Attach icon must expose TalkBack stateDescription",
                chatComposer.contains("stateDescription = stateLabel"));
        assertTrue("Attach icon must update TalkBack hide contentDescription",
                chatComposer.contains("R.string.attach_media_hide_cd"));
        assertTrue("Attach icon keeps its stable id in the pill",
                chatComposer.contains("tag(\"chat_attach_toggle\")"));
        assertTrue("Voice icon keeps its stable id in the pill",
                chatComposer.contains("tag(\"voice_record\")"));

        String enStrings = read(root.resolve("app/src/main/res/values/strings.xml"));
        String plStrings = read(root.resolve("app/src/main/res/values-pl/strings.xml"));
        String[] requiredKeys = {
                "attach_media_cd",
                "attach_media_hide_cd",
                "attach_media_state_expanded",
                "attach_media_state_collapsed",
                "settings_group_normal",
                "settings_group_advanced",
        };
        for (String key : requiredKeys) {
            String attr = "name=\"" + key + "\"";
            assertTrue("Missing EN string: " + key, enStrings.contains(attr));
            assertTrue("Missing PL string: " + key, plStrings.contains(attr));
        }

        // Settings are screens now: no gold Normal/Advanced segment, no
        // back-to-chat duplicating the bottom navigation, no hint walls.
        for (String removed : new String[] {
                "back_to_chat",
                "settings_mode_normal_hint",
                "settings_mode_advanced_hint",
                "settings_switch_to_advanced",
        }) {
            String attr = "name=\"" + removed + "\"";
            assertFalse("Removed settings copy must stay removed: " + removed,
                    enStrings.contains(attr) || plStrings.contains(attr));
        }
        String navigation = read(root.resolve(
                "app/src/main/java/com/notcherry/lfm3pocket/SettingsNavigationController.kt"));
        assertTrue("Section rows must open section screens",
                navigation.contains("settings_row:") && navigation.contains("R.id.settings_back"));
        assertFalse("No segmented mode switcher in Settings",
                navigation.contains("segmented") || navigation.contains("setAdvancedMode"));
    }

    @Test
    public void chatStatusRendersOnceAndNeverLeaksAboveSettings() throws Exception {
        Path root = repoRoot();
        String viewer = read(root.resolve(
                "app/src/main/java/com/notcherry/lfm3pocket/MainRuntimeViewer.kt"));
        assertFalse("Chat wire status must not mirror into the shell line",
                viewer.contains("applyChatStatusDuringTurn"));
        assertTrue(viewer.contains("clearChatStatusForTurn"));
        String chatShell = read(root.resolve(
                "app/src/main/java/com/notcherry/lfm3pocket/ChatShellSection.kt"));
        String hide = chatShell.substring(chatShell.indexOf("fun hideChatUiWhenSettingsOpen"));
        assertTrue("Settings toggle must clear the shell status line",
                hide.substring(0, hide.indexOf("\n    }")).contains("clearChatStatusForTurn()"));
    }

    @Test
    public void chatAndHistoryKeepOneGoldAction() throws Exception {
        Path root = repoRoot();
        String chatShell = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/ChatShellSection.kt"));
        assertFalse("New chat must not be gold; Send is the one gold action",
                chatShell.contains("accentOutlined"));
        assertTrue("Fresh conversation title must not duplicate New chat",
                chatShell.contains("R.string.new_conversation_title"));
        String history = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/HistoryScreen.kt"));
        assertTrue("History keeps its gold New chat", history.contains("history_new_chat"));
        assertFalse("History Start/back must not be gold text",
                history.contains("colors = StillwaterControls.textButtonColors()"));
        String emptyCards = read(root.resolve("app/src/main/java/com/notcherry/lfm3pocket/EmptyConversationCards.kt"));
        assertFalse("Empty loading state is not a gold-bordered card",
                emptyCards.contains("atlas.accent"));
    }

    private static String read(Path path) throws IOException {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(path.toFile()), StandardCharsets.UTF_8))) {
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
}
