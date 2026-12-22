package com.notcherry.lfm3pocket;

import android.content.Context;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class InferenceSettingsE2eTest {
    private static final long WAIT=12000;
    /**
     * Context/threads/response length are automatic: Settings exposes no
     * limit fields, the engine is configured with an unlimited response
     * (maxTokens == context), and that survives recreation and the
     * prepare/verify process restart.
     */
    @Test public void automaticSizingHasNoLimitFieldsAndSurvivesRecreation() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        TestLfm3PocketApplication app=(TestLfm3PocketApplication)context.getApplicationContext();
        String phase=InstrumentationRegistry.getArguments().getString("settingsPhase", "");
        if(!phase.equals("verify")) {
            File model=new File(context.getFilesDir(),"settings-test.gguf");TestGgufFixtures.model(model);
            context.getSharedPreferences("MainActivity",0).edit().clear().putString("model",model.getAbsolutePath()).commit();
        }
        UiDevice device=UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        String pkg=context.getPackageName();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_attach_toggle").enabled(true)),WAIT));
            verifyAutomatic(scenario,device,pkg,app);
            if(phase.equals("prepare") || phase.equals("verify")) return;
            scenario.recreate();
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_attach_toggle").enabled(true)),WAIT));
            verifyAutomatic(scenario,device,pkg,app);
        }
    }
    private void verifyAutomatic(ActivityScenario<MainActivity> scenario,UiDevice device,String pkg,TestLfm3PocketApplication app) throws Exception {
        SettingsScrollHelper.openSettings(device,pkg,WAIT);
        assertNotNull(SettingsScrollHelper.scrollToText(
                scenario,device,"Context, threads and response length are automatic",false,WAIT));
        // The old limit fields are gone from the hierarchy entirely.
        assertNull(device.findObject(By.res(pkg,"settings_context")));
        assertNull(device.findObject(By.res(pkg,"settings_threads")));
        assertNull(device.findObject(By.res(pkg,"settings_tokens")));
        InferenceSettings configured=app.scriptedEngine().configuredSettings();
        assertNotNull(configured);
        assertTrue("context 4096 or 8192, was "+configured.contextTokens,
                configured.contextTokens==4096 || configured.contextTokens==8192);
        assertEquals("response unlimited within context",
                configured.contextTokens, configured.maxTokens);
        assertTrue(configured.threads>=1 && configured.threads<=8);
        assertTrue(configured.summary().contains("Response unlimited"));
    }
}
