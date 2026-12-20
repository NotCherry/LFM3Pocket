package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.StaleObjectException;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

/**
 * R02 EMU-FAKE stress/lifecycle: unload/reload loops, stop recovery, background mic release,
 * and local diagnostics breadcrumbs with an explicit no-telemetry contract.
 */
@RunWith(AndroidJUnit4.class)
public final class DiagnosticsStressE2eTest {
    private static final long UI_TIMEOUT_MS = 60000L;
    private TestLfm3PocketApplication app;
    private Context context;
    private UiDevice device;
    private String pkg;

    @Before public void setup() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        pkg = context.getPackageName();
        app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        app.resetCapture(false);
        app.capturePermission(true);
        app.diagnostics().clear();
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        File model = new File(context.getFilesDir(), "diagnostics-stress-model.gguf");
        TestGgufFixtures.model(model);
        assertTrue(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).edit().clear()
                .putString("model", model.getAbsolutePath())
                .putString("model_name", "Stress local model")
                .putBoolean("search_enabled", false)
                .commit());
    }

    @After public void cleanup() {
        app.capturePermission(false);
    }

    private UiObject2 waitEnabled(String id) {
        // Poll the plain selector and read isEnabled() on the node itself.
        // The enabled(true) selector criteria is evaluated against
        // UiAutomator's cached accessibility snapshot, which goes stale on
        // a static screen: after busy clears ("Response stopped" painted,
        // attach semantics enabled again) the snapshot still reports the
        // node disabled and no further accessibility event invalidates it,
        // so both device.wait(Until...) and findObject(enabled(true)) time
        // out while the live node is present, visible and enabled.
        // Reproduced deterministically on API 30/4 GB (the CI shape).
        long deadline = android.os.SystemClock.elapsedRealtime() + UI_TIMEOUT_MS;
        UiObject2 object = null;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            object = device.findObject(By.res(pkg, id));
            if (object != null) {
                try {
                    if (object.isEnabled()) return object;
                } catch (StaleObjectException stale) {
                    // Node recomposed between find and read; re-find.
                }
            }
            android.os.SystemClock.sleep(150L);
        }
        fail("Expected enabled control: " + id);
        return null;
    }

    private void clickText(ActivityScenario<MainActivity> scenario, String text) {
        UiObject2 button = SettingsScrollHelper.scrollToText(scenario, device, text, true, UI_TIMEOUT_MS);
        assertNotNull("Expected control: " + text, button);
        button.click();
    }

    private void openSettings() {
        SettingsScrollHelper.openSettings(device, pkg, UI_TIMEOUT_MS);
    }

    private void backToChat() {
        UiObject2 back = device.wait(Until.findObject(By.res(pkg, "nav_chat").enabled(true)), UI_TIMEOUT_MS);
        assertNotNull("nav_chat", back);
        back.click();
        assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_send")), UI_TIMEOUT_MS));
    }

    @Test public void unloadReloadStopLoopsRecoverWithoutStrandedMicOrTelemetry() throws Exception {
        assertFalse(app.diagnostics().uploadsTelemetry());
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            waitEnabled("chat_attach_toggle");
            long loadDeadline = android.os.SystemClock.elapsedRealtime() + UI_TIMEOUT_MS;
            while (app.diagnostics().count(LocalDiagnostics.Kind.MODEL_LOAD) < 1
                    && android.os.SystemClock.elapsedRealtime() < loadDeadline) {
                android.os.SystemClock.sleep(50L);
            }
            assertTrue("Initial model load must leave a local diagnostic breadcrumb",
                    app.diagnostics().count(LocalDiagnostics.Kind.MODEL_LOAD) >= 1);

            for (int i = 0; i < 3; i++) {
                // Unload/Load live on the Atlas Settings host (U10/U15), not the chat viewport.
                openSettings();
                clickText(scenario, "Unload model");
                backToChat();
                assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_send").enabled(false)), UI_TIMEOUT_MS));
                openSettings();
                clickText(scenario, "Load model");
                backToChat();
                waitEnabled("chat_attach_toggle");
                app.diagnostics().record(LocalDiagnostics.Kind.STRESS, 0, "unload-reload-" + i);

                TestLfm3PocketApplication.ScriptedInferenceEngine engine = app.scriptedEngine();
                engine.resetForTest();
                engine.holdFirstToken();
                SettingsScrollHelper.typeIntoChat(
                        device, pkg, "Stress turn " + i, UI_TIMEOUT_MS).click();
                assertTrue(engine.awaitGenerationStarted());
                engine.releaseFirstToken();
                // Wait for this iteration's streamed token (prior iterations already
                // leave FAKE_STREAM_BEGIN in the transcript).
                final int expectedStreams = i + 1;
                long streamDeadline = android.os.SystemClock.elapsedRealtime() + UI_TIMEOUT_MS;
                boolean sawNewStream = false;
                while (android.os.SystemClock.elapsedRealtime() < streamDeadline) {
                    String text = "";
                    try {
                        UiObject2 transcript = device.findObject(By.res(pkg, "chat_transcript"));
                        text = transcript == null || transcript.getText() == null ? "" : transcript.getText();
                    } catch (StaleObjectException stale) {
                        // Transcript recomposes while streaming; re-find next poll.
                    }
                    if (text.split("FAKE_STREAM_BEGIN", -1).length - 1 >= expectedStreams) {
                        sawNewStream = true;
                        break;
                    }
                    android.os.SystemClock.sleep(50L);
                }
                assertTrue("Expected FAKE_STREAM_BEGIN #" + expectedStreams + " for iteration " + i, sawNewStream);
                waitEnabled("chat_stop").click();
                String actualText = "<missing>";
                long stopDeadline = android.os.SystemClock.elapsedRealtime() + UI_TIMEOUT_MS;
                while (android.os.SystemClock.elapsedRealtime() < stopDeadline) {
                    try {
                        UiObject2 actual = device.findObject(By.res(pkg, "chat_live_status"));
                        actualText = actual == null ? "<missing>" : String.valueOf(actual.getText());
                    } catch (StaleObjectException stale) {
                        actualText = "<stale>";
                    }
                    if (actualText.contains("Response stopped")) break;
                    android.os.SystemClock.sleep(100L);
                }
                assertTrue("Expected Response stopped on iteration " + i + ", actual=" + actualText,
                        actualText.contains("Response stopped"));
                waitEnabled("chat_attach_toggle");
                app.diagnostics().record(LocalDiagnostics.Kind.TURN_COMPLETE, 0, "stopped-stress-" + i);
            }

            int openedBefore = app.captureOpened();
            waitEnabled("voice_record").click();
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_status")
                    .textContains("Recording voice input")), UI_TIMEOUT_MS));
            assertTrue(app.awaitCaptured());
            scenario.moveToState(Lifecycle.State.CREATED);
            assertTrue("Background must release the mic source", app.awaitCaptureReleased());
            scenario.moveToState(Lifecycle.State.RESUMED);
            waitEnabled("chat_attach_toggle");
            assertEquals("Background cancel must not reopen capture automatically",
                    openedBefore + 1, app.captureOpened());

            File diagnosticsFile = new File(context.getFilesDir(), "diagnostics.ndjson");
            app.diagnostics().writeTo(diagnosticsFile);
            assertTrue(diagnosticsFile.isFile());
            assertTrue(diagnosticsFile.length() > 0);
            assertTrue(app.diagnostics().count(LocalDiagnostics.Kind.MODEL_LOAD) >= 4);
            assertTrue(app.diagnostics().count(LocalDiagnostics.Kind.STRESS) >= 3);
            assertFalse(app.diagnostics().uploadsTelemetry());
        }
    }
}
