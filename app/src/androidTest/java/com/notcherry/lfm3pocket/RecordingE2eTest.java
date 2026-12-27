package com.notcherry.lfm3pocket;

import android.content.Context;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import org.junit.*;
import java.io.File;
import static org.junit.Assert.*;

/** Real UI with injected permission/PCM; actual Android permission denial remains ChatUiE2eTest. */
public final class RecordingE2eTest {
    private TestLfm3PocketApplication app;private Context context;private UiDevice device;private String pkg;
    @Before public void setup()throws Exception{
        context=InstrumentationRegistry.getInstrumentation().getTargetContext();pkg=context.getPackageName();
        app=(TestLfm3PocketApplication)context.getApplicationContext();app.resetCapture(false);
        device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        app.capturePermission(true);
        File model=new File(context.getFilesDir(),"record-ui-model.gguf");TestGgufFixtures.model(model);
        context.getSharedPreferences("MainActivity",0).edit().clear().putString("model",model.getAbsolutePath()).commit();
        File dir=new File(context.getCacheDir(),"recordings");if(dir.isDirectory())for(File f:dir.listFiles())f.delete();
    }
    @After public void cleanup(){app.capturePermission(false);}
    private void click(){UiObject2 v=device.wait(Until.findObject(By.res(pkg,"voice_record").enabled(true)),12000);assertNotNull(v);v.click();}
    private void status(String text){assertNotNull(text,device.wait(Until.findObject(By.res(pkg,"chat_status").textContains(text)),12000));}
    private void ready(){assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_attach_toggle").enabled(true)),12000));}
    @Test public void explicitCaptureStopsAndAttachesWav()throws Exception{
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            ready();assertEquals(0,app.captureOpened());click();status("Recording voice input");assertTrue(app.awaitCaptured());
            click();status("Voice recording attached");ready();assertTrue(app.awaitCaptureReleased());
            File[] files=new File(context.getCacheDir(),"recordings").listFiles();assertNotNull(files);assertEquals(1,files.length);
            assertTrue(files[0].getName().endsWith(".wav"));assertEquals(8236,files[0].length());
        }
    }
    @Test public void capturedWavIsPassedToLocalInferenceAndCleanedAfterward()throws Exception{
        app.scriptedEngine().resetForTest();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            ready();click();status("Recording voice input");assertTrue(app.awaitCaptured());
            click();status("Voice recording attached");ready();assertTrue(app.awaitCaptureReleased());
            String[] path={null};scenario.onActivity(activity->path[0]=activity.pendingMediaPathForTest());
            assertNotNull("Stopped microphone capture should remain pending for the turn",path[0]);
            File wav=new File(path[0]);assertTrue(wav.isFile());
            app.scriptedEngine().holdFirstToken();
            SettingsScrollHelper.typeIntoChat(device,pkg,
                    "Transcribe this recording and tell me what was said.",12000).click();
            assertTrue("The fake local inference adapter should receive the turn",app.scriptedEngine().awaitGenerationStarted());
            assertEquals("Voice turns must make a separate local ASR call",1,app.scriptedEngine().asrCallCount());
            assertTrue(app.scriptedEngine().lastAsrPrompt().contains("Perform ASR."));
            assertEquals("The exact private WAV path must reach the ASR pass",
                    java.util.Collections.singletonList(path[0]),app.scriptedEngine().mediaByCall().get(0));
            assertTrue("Typed voice questions stay in the assistant prompt",
                    app.scriptedEngine().lastPrompt().contains("Transcribe this recording"));
            assertFalse("Successful ASR must not re-attach the WAV to the assistant turn",
                    app.scriptedEngine().lastPrompt().contains("<__media__>"));
            assertTrue("Assistant media list must be empty after successful ASR",
                    app.scriptedEngine().mediaByCall().get(1).isEmpty());
            assertFalse("Search remains disabled for captured audio",app.scriptedEngine().lastPrompt().contains("search.example"));
            app.scriptedEngine().releaseFirstToken();
            assertNotNull("Fake inference should stream a response for the captured turn",device.wait(
                    Until.findObject(By.res(pkg,"chat_transcript").textContains("FAKE_STREAM_BEGIN")),12000));
            assertTrue("Send must be replaced by Stop while generating",
                    device.wait(Until.gone(By.res(pkg,"chat_send")),12000));
            device.waitForIdle();
            UiObject2 stop=device.wait(Until.findObject(By.res(pkg,"chat_stop").enabled(true)),12000);assertNotNull(stop);stop.click();
            assertNotNull("The chat should finish the cancelled inference turn",device.wait(
                    Until.findObject(By.res(pkg,"chat_live_status").textContains("Response stopped")),12000));
            long deadline=android.os.SystemClock.elapsedRealtime()+5000;
            while(wav.exists()&&android.os.SystemClock.elapsedRealtime()<deadline)Thread.sleep(25);
            assertFalse("Inference completion/cancellation must remove the temporary WAV",wav.exists());
        }
    }
    @Test public void shortCaptureRecoversForAnotherUserAttempt()throws Exception{
        app.shortCapture(true);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            ready();click();status("Recording voice input");click();status("too short");ready();
            app.shortCapture(false);click();assertTrue(app.awaitCaptured());click();status("Voice recording attached");ready();
            assertEquals(2,app.captureOpened());
        }
    }
    @Test public void backgroundingCancelsCaptureAndDoesNotRestartIt()throws Exception{
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            ready();click();status("Recording voice input");assertTrue(app.awaitCaptured());
            scenario.moveToState(Lifecycle.State.CREATED);assertTrue(app.awaitCaptureReleased());
            scenario.moveToState(Lifecycle.State.RESUMED);ready();assertEquals(1,app.captureOpened());
            assertEquals(0,new File(context.getCacheDir(),"recordings").list().length);
        }
    }
    @Test public void omniAudioModelUsesTapToRecordAttachmentChipAndNormalChatTurn()throws Exception{
        app.scriptedEngine().resetForTest();
        app.scriptedEngine().setSupportsVoiceAudioIn(true);
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)){
            ready();
            // Even when an Omni audio-capable model is loaded, single tap uses tap-to-record (no PTT hijack).
            click();status("Recording voice input");assertTrue(app.awaitCaptured());
            click();status("Voice recording attached");ready();assertTrue(app.awaitCaptureReleased());
            assertNotNull("Pending voice attachment chip should appear above composer",
                    device.wait(Until.findObject(By.res(pkg,"audio_attachment")),12000));
            String[] firstPath={null};scenario.onActivity(activity->firstPath[0]=activity.pendingMediaPathForTest());
            assertNotNull(firstPath[0]);
            File firstWav=new File(firstPath[0]);assertTrue(firstWav.isFile());

            // Removing the chip deletes the temp WAV and hides the chip.
            UiObject2 remove=device.wait(Until.findObject(By.res(pkg,"audio_remove").enabled(true)),12000);
            assertNotNull(remove);remove.click();
            status("Voice recording removed");
            assertTrue("Audio chip should disappear after Remove",
                    device.wait(Until.gone(By.res(pkg,"audio_attachment")),12000));
            assertFalse("Removed WAV should be deleted",firstWav.exists());

            // Record again and send as a normal conversation turn without typing text.
            click();status("Recording voice input");assertTrue(app.awaitCaptured());
            click();status("Voice recording attached");ready();assertTrue(app.awaitCaptureReleased());
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"audio_attachment")),12000));
            app.scriptedEngine().holdFirstToken();
            UiObject2 send=device.wait(Until.findObject(By.res(pkg,"chat_send").enabled(true)),12000);
            assertNotNull(send);send.click();
            assertTrue("Voice attachment turn should submit to normal ChatSession",
                    app.scriptedEngine().awaitGenerationStarted());
            assertEquals(1,app.scriptedEngine().asrCallCount());
            app.scriptedEngine().releaseFirstToken();
            app.scriptedEngine().completeFirstTurn();
            assertNotNull("Agent reply should appear in normal chat transcript",device.wait(
                    Until.findObject(By.res(pkg,"chat_transcript").textContains("FAKE_STREAM_BEGIN")),12000));
            assertTrue("Audio chip should clear after submit",
                    device.wait(Until.gone(By.res(pkg,"audio_attachment")),12000));
        }
    }
}
