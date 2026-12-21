package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Rect;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * Real emulator UI interactions using a deterministic fake model, never LFM3 weights.
 * Device.wait(Until...) uses conditions and deadlines rather than fixed sleeps.
 */
@RunWith(AndroidJUnit4.class)
public final class ChatUiE2eTest {
    private static final long UI_TIMEOUT_MS = 12000L;
    private TestLfm3PocketApplication app;
    private UiDevice device;
    private String packageName;

    @Before public void prepareFakeModel() throws IOException {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        packageName = context.getPackageName();

        // MainActivity restores an existing private model path on startup.
        // The injected fake accepts this metadata-only fixture without ever invoking JNI.
        File file = new File(context.getFilesDir(), "ui-e2e-dummy.gguf");
        TestGgufFixtures.model(file);
        assertTrue(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .edit().clear()
                .putString("model", file.getAbsolutePath())
                .putBoolean("search_enabled", false)
                .commit());
    }

    private UiObject2 awaitEnabled(String id) {
        UiObject2 object = device.wait(
                Until.findObject(By.res(packageName, id).enabled(true)), UI_TIMEOUT_MS);
        assertNotNull("Expected enabled UI control: " + id, object);
        return object;
    }

    // Compose BasicTextField + UiAutomator setText occasionally drops the
    // edit when the field is not focused yet (Send stays quiet). Focus,
    // set, and re-set bounded until Send actually enables.
    private UiObject2 typeAndAwaitSend(String text) {
        for (int attempt = 0; attempt < 3; attempt++) {
            UiObject2 input = device.wait(
                    Until.findObject(By.res(packageName, "chat_input")), UI_TIMEOUT_MS);
            assertNotNull(input);
            input.click();
            input.setText(text);
            UiObject2 send = device.wait(Until.findObject(
                    By.res(packageName, "chat_send").enabled(true)), 4000);
            if (send != null) return send;
        }
        return awaitEnabled("chat_send");
    }

    private UiObject2 awaitTranscript(String token) {
        UiObject2 object = device.wait(Until.findObject(
                By.res(packageName, "chat_transcript").textContains(token)), UI_TIMEOUT_MS);
        assertNotNull("Expected rendered transcript token: " + token, object);
        return object;
    }

    @Test public void launchStreamCancelAndRetryRecoversVisibleChatControls() throws Exception {
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            // Real Activity launch, async fake model load, and UI readiness.
            awaitEnabled("chat_attach_toggle");
            assertTrue(app.scriptedEngine().loadedPath().endsWith("ui-e2e-dummy.gguf"));
            // Batch 2: Send stays quiet until the composer has text.
            assertFalse("Send must be disabled with an empty composer",
                    device.findObject(By.res(packageName, "chat_send")).isEnabled());
            // #567: no permanent Mode strip; local/offline is the default
            // state and the one status line carries turn state.
            assertTrue("Mode strip must not render beside the composer",
                    device.wait(Until.gone(By.res(packageName,"chat_live_mode")),UI_TIMEOUT_MS));

            UiObject2 input = device.wait(
                    Until.findObject(By.res(packageName, "chat_input")), UI_TIMEOUT_MS);
            assertNotNull(input);
            app.scriptedEngine().holdFirstToken();
            typeAndAwaitSend("First prompt").click();

            // Progress and mode must be visible before the fake model emits its first token.
            assertTrue(app.scriptedEngine().awaitGenerationStarted());
            UiObject2 status=device.wait(Until.findObject(By.res(packageName,"chat_live_status")
                    .textContains("Local / offline")),UI_TIMEOUT_MS);
            assertNotNull("Local inference status should appear before the first token",status);
            assertTrue(status.getText().contains("preparing response"));
            UiObject2 transcriptBeforeToken=device.findObject(By.res(packageName,"chat_transcript"));
            assertNotNull(transcriptBeforeToken);
            Rect statusBounds=status.getVisibleBounds();
            Rect transcriptBounds=transcriptBeforeToken.getVisibleBounds();
            Rect inputBounds=input.getVisibleBounds();
            assertTrue("Live mode/status should sit below the scrollable transcript",
                    statusBounds.top>transcriptBounds.top);
            assertTrue("Live status should sit beside, above the message composer",
                    inputBounds.top>statusBounds.top);
            app.scriptedEngine().releaseFirstToken();

            // The scripted model now blocks after the first streamed piece.
            awaitTranscript("FAKE_STREAM_BEGIN");
            // Stable composer slots: Stop replaces Send while generating,
            // never both (button count must not shift/overflow).
            assertTrue("Send must be replaced by Stop while generating",
                    device.wait(Until.gone(By.res(packageName,"chat_send")),UI_TIMEOUT_MS));
            awaitEnabled("chat_stop").click();

            // stop() releases the model; UI must recover before the next turn.
            awaitEnabled("chat_attach_toggle");
            assertNotNull(device.wait(Until.findObject(By.res(packageName,"chat_live_status")
                    .textContains("Response stopped")),UI_TIMEOUT_MS));
            awaitTranscript("FAKE_STREAM_BEGIN");
            UiObject2 retryInput = device.findObject(By.res(packageName, "chat_input"));
            assertNotNull(retryInput);
            typeAndAwaitSend("Retry prompt").click();

            UiObject2 transcript = awaitTranscript("FAKE_RETRY_COMPLETE");
            assertNotNull(device.wait(Until.findObject(By.res(packageName,"chat_live_status")
                    .textContains("Response complete · local model")),UI_TIMEOUT_MS));
            assertTrue(transcript.getText().contains("First prompt"));
            assertTrue(transcript.getText().contains("Retry prompt"));
            assertEquals(2, app.scriptedEngine().callCount());
            assertTrue(app.scriptedEngine().lastPrompt().contains("First prompt"));
            assertTrue(app.scriptedEngine().lastPrompt().contains("FAKE_STREAM_BEGIN"));
            assertTrue(app.scriptedEngine().lastPrompt().contains("Retry prompt"));
            assertEquals("Cancelled partial response must appear exactly once", 1,
                    transcript.getText().split("FAKE_STREAM_BEGIN", -1).length - 1);
            awaitEnabled("chat_attach_toggle");
            assertNull("Stop should hide once generation finishes",
                    device.findObject(By.res(packageName, "chat_stop")));
        }
    }

    @Test public void inferenceFailureIsVisibleAndRestoresSendControl() throws Exception {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            awaitEnabled("chat_attach_toggle");
            app.scriptedEngine().failNextGeneration();
            UiObject2 input=device.findObject(By.res(packageName,"chat_input"));
            assertNotNull(input);typeAndAwaitSend("Fail visibly").click();
            UiObject2 recovered=device.wait(Until.findObject(By.res(packageName,"chat_attach_toggle").enabled(true)),UI_TIMEOUT_MS);
            assertNotNull("Chat controls must recover after failed inference",recovered);
            assertEquals(1,app.scriptedEngine().callCount());
            UiObject2 failure=device.wait(Until.findObject(By.res(packageName,"chat_live_status")
                    .textContains("Response failed")),UI_TIMEOUT_MS);
            assertNotNull("Generation failure should be shown in the chat",failure);
            assertTrue(failure.getText().contains("offline"));
            awaitEnabled("chat_attach_toggle");
        }
    }
    @Test public void textChatDoesNotRequestCameraPermissionAndSurvivesPermissionDenial()
            throws Exception {
        // Declaring CAMERA supports explicit flashlight use. Text chat must not
        // trigger the runtime dialog or require that permission.
        String[] requested = app.getPackageManager()
                .getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions;
        assertTrue("Flashlight needs CAMERA declared in the manifest", requested != null &&
                Arrays.asList(requested).contains(Manifest.permission.CAMERA));
        assertEquals(PackageManager.PERMISSION_DENIED,
                app.checkSelfPermission(Manifest.permission.CAMERA));
        assertEquals(PackageManager.PERMISSION_DENIED,
                app.checkSelfPermission(Manifest.permission.RECORD_AUDIO));

        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            awaitEnabled("chat_attach_toggle");
            awaitEnabled("voice_record").click();

            // Android API 30's permission controller uses "Don't allow"; accept
            // the standard "Deny" label too, without depending on its package name.
            UiObject2 deny = device.wait(Until.findObject(By.text(
                    Pattern.compile("(?i)(.*don.t allow.*|.*deny.*)"))), UI_TIMEOUT_MS);
            assertNotNull("Microphone permission denial action was not shown", deny);
            deny.click();
            assertNotNull("Expected microphone denied status on actual Activity",
                    device.wait(Until.findObject(By.res(packageName, "chat_status")
                            .textContains("Microphone access is needed")), UI_TIMEOUT_MS));

            // Same focus+retry typing as every other send in this class: a bare
            // setText after the permission dialog can drop the edit and leave
            // Send quiet (CI shard 2 flake, 2026-12-19).
            typeAndAwaitSend("Text is still available").click();
            awaitTranscript("FAKE_STREAM_BEGIN");
            awaitEnabled("chat_stop").click();
            awaitEnabled("chat_attach_toggle");
            assertEquals("Text chat must not request camera access for flashlight use",
                    PackageManager.PERMISSION_DENIED,
                    app.checkSelfPermission(Manifest.permission.CAMERA));
            assertEquals(PackageManager.PERMISSION_DENIED,
                    app.checkSelfPermission(Manifest.permission.RECORD_AUDIO));
        }
    }

    @Test public void denyingCameraPermissionShowsClearStatusAndKeepsTextChatAvailable() {
        assertEquals(PackageManager.PERMISSION_DENIED,
                app.checkSelfPermission(Manifest.permission.CAMERA));
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            SettingsScrollHelper.openAttachTray(device, packageName, UI_TIMEOUT_MS);
            awaitEnabled("chat_camera").click();
            UiObject2 deny = device.wait(Until.findObject(By.text(
                    Pattern.compile("(?i)(.*don.t allow.*|.*deny.*)"))), UI_TIMEOUT_MS);
            assertNotNull("Camera permission denial action was not shown", deny);
            deny.click();
            assertNotNull("Camera denial should be explained in chat",
                    device.wait(Until.findObject(By.res(packageName, "chat_status")
                            .textContains("Camera access is needed")), UI_TIMEOUT_MS));
            assertEquals(PackageManager.PERMISSION_DENIED,
                    app.checkSelfPermission(Manifest.permission.CAMERA));
            awaitEnabled("chat_attach_toggle");
        }
    }

    @Test public void recreateDuringGenerationKeepsTheRunningTurn() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            awaitEnabled("chat_attach_toggle");
            typeAndAwaitSend("Old activity turn").click();
            awaitTranscript("FAKE_STREAM_BEGIN");
            scenario.recreate();
            UiObject2 transcript = awaitTranscript("Old activity turn");
            assertTrue(transcript.getText().contains("FAKE_STREAM_BEGIN"));
            awaitEnabled("chat_stop").click();
            awaitEnabled("chat_attach_toggle");
            assertEquals(1, app.scriptedEngine().callCount());
        }
    }

    @Test public void clearingAnActiveTurnDoesNotResurrectStaleTokens() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            awaitEnabled("chat_attach_toggle");
            typeAndAwaitSend("Discard this turn").click();
            awaitTranscript("FAKE_STREAM_BEGIN");
            awaitEnabled("chat_conversation_options").click();
            UiObject2 clearItem = device.wait(
                    Until.findObject(By.res(packageName, "chat_clear").enabled(true)),
                    UI_TIMEOUT_MS);
            assertNotNull("Clear must be in the conversation overflow", clearItem);
            clearItem.click();
            awaitEnabled("chat_attach_toggle");
            UiObject2 transcript = awaitTranscript("No conversation yet.");
            assertFalse(transcript.getText().contains("FAKE_STREAM_BEGIN"));
            assertFalse(transcript.getText().contains("Discard this turn"));
        }
    }

    @Test public void scriptedThinkTagsDoNotAppearInFlatTranscript() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            awaitEnabled("chat_attach_toggle");
            app.scriptedEngine().setAssistantTokenOverride(
                    "<think>hidden plan</think>Visible clean answer");
            app.scriptedEngine().holdFirstToken();
            typeAndAwaitSend("Strip think tags").click();
            assertTrue(app.scriptedEngine().awaitGenerationStarted());
            app.scriptedEngine().releaseFirstToken();
            awaitTranscript("Visible clean answer");
            app.scriptedEngine().completeFirstTurn();
            assertNotNull(device.wait(Until.findObject(By.res(packageName, "chat_live_status")
                    .textContains("Response complete")), UI_TIMEOUT_MS));
            UiObject2 transcript = device.findObject(By.res(packageName, "chat_transcript"));
            assertNotNull(transcript);
            String flat = transcript.getText();
            assertTrue(flat.contains("Visible clean answer"));
            assertFalse(flat.contains("<think>"));
            assertFalse(flat.contains("</think>"));
            assertFalse(flat.contains("hidden plan"));
            awaitEnabled("chat_attach_toggle");
        }
    }

}
