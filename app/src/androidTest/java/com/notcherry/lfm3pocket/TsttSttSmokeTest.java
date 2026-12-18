package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Device smoke + chat UI E2E test for optional spelabs-ai/tstt C99 STT integration.
 */
@RunWith(AndroidJUnit4.class)
public class TsttSttSmokeTest {
    private static final long UI_TIMEOUT_MS = 20_000L;

    @After public void resetPrefs() {
        TsttBridge.testHook = null;
        TsttBridge.resetLoadedModel();
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        if (app instanceof TestLfm3PocketApplication) {
            ((TestLfm3PocketApplication) app).capturePermission(false);
        }
        RuntimePreferences prefs = new RuntimePreferences(app);
        prefs.setSpeechInputMode(SpeechInputMode.OMNI_AUDIO);
        prefs.setTsttModelPath("");
    }

    @Test public void persistsTsttSelectionAndResolvesProvider() {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        RuntimePreferences prefs = new RuntimePreferences(app);
        prefs.setSpeechInputMode(SpeechInputMode.TSTT_STT);
        assertEquals(SpeechInputMode.TSTT_STT, new RuntimePreferences(app).speechInputMode());
        assertEquals(SpeechInputMode.TSTT_STT, SpeechInputProviders.current(app).mode());
        assertTrue(SpeechInputProviders.usesSttTextPipeline(app));
    }

    @Test public void unavailableTsttFailsSafelyWithoutModel() {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        RuntimePreferences prefs = new RuntimePreferences(app);
        prefs.setSpeechInputMode(SpeechInputMode.TSTT_STT);
        prefs.setTsttModelPath("");
        SttProvider provider = SpeechInputProviders.current(app);
        SttAvailability availability = provider.availability(app);
        assertFalse("tstt should be unavailable without a model configured", availability.available);
        SttResult result = provider.transcribe(app, new File(app.getCacheDir(), "missing.wav"), new AtomicBoolean(false));
        assertNotNull(result);
        assertTrue(result.status == SttResult.Status.UNAVAILABLE || result.status == SttResult.Status.ERROR);
    }

    @Test public void chatVoiceInputTapToRecordTranscribesViaTsttAndSendsToChat() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String pkg = context.getPackageName();
        TestLfm3PocketApplication app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.resetCapture(false);
        app.capturePermission(true);
        app.scriptedEngine().resetForTest();
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());

        File model = new File(context.getFilesDir(), "tstt-chat-model.gguf");
        TestGgufFixtures.model(model);
        File tsttModel = new File(context.getFilesDir(), "tstt/tiny.q8.tstt");
        tsttModel.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(tsttModel)) {
            out.write(new byte[] { 1, 2, 3, 4 });
        }
        assertTrue(context.getSharedPreferences(RuntimePreferences.FILE, 0).edit().clear()
                .putString("model", model.getAbsolutePath())
                .putString("speech_input_mode", SpeechInputMode.TSTT_STT.wireName)
                .putString("tstt_model_path", tsttModel.getAbsolutePath())
                .putBoolean("search_enabled", false).commit());

        TsttBridge.testHook = new TsttBridge.TestHook() {
            @Override public SttAvailability availability(String modelPath) {
                return SttAvailability.ready();
            }
            @Override public SttResult transcribe(String modelPath, float[] pcm16kMono, AtomicBoolean cancelled) {
                assertTrue("Expected captured 16 kHz samples", pcm16kMono != null && pcm16kMono.length >= 4000);
                return SttResult.ok("Hello from tstt C99");
            }
        };

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            UiObject2 send = device.wait(Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)), UI_TIMEOUT_MS);
            assertNotNull("Expected enabled chat_attach_toggle (chat ready)", send);
            UiObject2 record = device.wait(Until.findObject(By.res(pkg, "voice_record").enabled(true)), UI_TIMEOUT_MS);
            assertNotNull("Expected enabled voice_record", record);
            record.click();
            assertNotNull("Tap must start recording in tstt mode",
                    device.wait(Until.findObject(By.res(pkg, "chat_status").textContains("Recording voice input")),
                            UI_TIMEOUT_MS));
            assertTrue(app.awaitCaptured());

            app.scriptedEngine().holdFirstToken();
            record = device.wait(Until.findObject(By.res(pkg, "voice_record").enabled(true)), UI_TIMEOUT_MS);
            assertNotNull(record);
            record.click();
            assertTrue(app.awaitCaptureReleased());
            assertTrue("Recognized tstt transcript must submit to chat engine",
                    app.scriptedEngine().awaitGenerationStarted());
            assertEquals("tstt STT must not invoke Omni ASR pass", 0, app.scriptedEngine().asrCallCount());
            assertTrue("Prompt must contain tstt transcript",
                    app.scriptedEngine().lastPrompt().contains("Hello from tstt C99"));
            app.scriptedEngine().releaseFirstToken();
            app.scriptedEngine().completeFirstTurn();
            assertNotNull("Transcribed user turn and reply must appear in chat transcript",
                    device.wait(Until.findObject(By.res(pkg, "chat_transcript")
                            .textContains("Hello from tstt C99")), UI_TIMEOUT_MS));
        }
    }
}
