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
    @Test public void invalidSettingsAreRejectedAndSavedLimitsSurviveRecreation() throws Exception {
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
            if(phase.equals("verify")) {
                verifyLimits(scenario,device,pkg,app);
                restoreDefaults(scenario,device,pkg);
                return;
            }
            openSettings(device,pkg);fields(scenario,device,pkg,"300","2","128");saveInference(device,pkg);
            assertNotNull(device.wait(Until.findObject(By.textContains("Context must be")),WAIT));
            fields(scenario,device,pkg,"2048","2","128");saveInference(device,pkg);
            assertNotNull(SettingsScrollHelper.scrollToText(
                    scenario,device,"Context 2048 • Threads 2 • Max 128 • Prompt lookup off",true,WAIT));
            if(phase.equals("prepare")) return;
            scenario.recreate();
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_attach_toggle").enabled(true)),WAIT));
            verifyLimits(scenario,device,pkg,app);
            restoreDefaults(scenario,device,pkg);
        }
    }
    private void verifyLimits(ActivityScenario<MainActivity> scenario,UiDevice device,String pkg,TestLfm3PocketApplication app) throws Exception {
        // Summary lives on the Settings host ModelManager (U10/U15), not the chat viewport.
        openSettings(device,pkg);
        assertNotNull(SettingsScrollHelper.scrollToText(
                scenario,device,"Context 2048 • Threads 2 • Max 128 • Prompt lookup off",true,WAIT));
        assertEquals(2048,app.scriptedEngine().configuredSettings().contextTokens);
        assertEquals(2,app.scriptedEngine().configuredSettings().threads);
        assertEquals(128,app.scriptedEngine().configuredSettings().maxTokens);
    }
    private void restoreDefaults(ActivityScenario<MainActivity> scenario,UiDevice device,String pkg) throws Exception {
        openSettings(device,pkg);fields(scenario,device,pkg,"4096","4","512");saveInference(device,pkg);
        assertNotNull(SettingsScrollHelper.scrollToText(
                scenario,device,"Context 4096 • Threads 4 • Max 512 • Prompt lookup off",true,WAIT));
    }
    private void openSettings(UiDevice device,String pkg) {
        SettingsScrollHelper.openSettings(device,pkg,WAIT);
    }
    private void saveInference(UiDevice device,String pkg) throws Exception {
        // Sticky Save sits outside model_configuration_scroll.
        UiObject2 save=device.wait(Until.findObject(By.res(pkg,"settings_save").enabled(true)),WAIT);
        assertNotNull("settings_save",save);save.click();
    }
    private void fields(ActivityScenario<MainActivity> scenario,UiDevice device,String pkg,String context,String threads,String tokens) throws Exception {
        setField(scenario,device,pkg,"settings_context",R.id.settings_context,context);
        setField(scenario,device,pkg,"settings_threads",R.id.settings_threads,threads);
        setField(scenario,device,pkg,"settings_tokens",R.id.settings_tokens,tokens);
    }
    private void setField(ActivityScenario<MainActivity> scenario,UiDevice device,String pkg,String id,int viewId,String value) throws Exception {
        SettingsScrollHelper.scrollToViewId(scenario,device,viewId);
        UiObject2 field=device.findObject(By.res(pkg,id));
        // Compose settings column: on the small API 35 AVD (320x640dp) the
        // inference fields sit below the fold and the legacy ScrollView
        // helper cannot scroll them into view. Swipe-search bounded.
        for(int swipe=0;field==null && swipe<12;swipe++) {
            // Deterministic: ask the real ScrollView to reveal the field.
            // Swipe gestures miss on the small AVD once the keyboard/error
            // banner shrinks the viewport.
            scenario.onActivity(activity -> {
                android.view.View target=activity.findViewById(viewId);
                android.widget.ScrollView scroll=
                        activity.findViewById(R.id.model_configuration_scroll);
                if(target==null || scroll==null) return;
                android.graphics.Rect rect=new android.graphics.Rect(
                        0,0,target.getWidth(),target.getHeight());
                try {
                    scroll.offsetDescendantRectToMyCoords(target,rect);
                    scroll.scrollTo(0,Math.max(0,rect.top-120));
                } catch(IllegalArgumentException ignored) { }
                target.requestRectangleOnScreen(
                        new android.graphics.Rect(0,0,target.getWidth(),target.getHeight()),true);
            });
            device.waitForIdle(500);
            try{Thread.sleep(600L);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            field=device.findObject(By.res(pkg,id));
            if(field==null) {
                int w=device.getDisplayWidth(), h=device.getDisplayHeight();
                if(swipe<6) device.swipe(w/2,h*3/4,w/2,h/2,24);
                else device.swipe(w/2,h/2,w/2,h*3/4,24);
                device.waitForIdle(500);
                field=device.findObject(By.res(pkg,id));
            }
        }
        if(field==null) {
            StringBuilder diag=new StringBuilder(id).append(" not found; visible texts:");
            for(UiObject2 o:device.findObjects(By.clazz("android.widget.TextView"))) {
                String t=o.getText(); if(t!=null && !t.isEmpty()) diag.append(" [").append(t).append("]");
            }
            diag.append(" buttons:");
            for(UiObject2 o:device.findObjects(By.clazz("android.widget.Button"))) {
                String t=o.getText(); diag.append(" [").append(t).append(" ").append(o.getVisibleBounds()).append("]");
            }
            diag.append(" edits:").append(device.findObjects(By.clazz("android.widget.EditText")).size());
            org.junit.Assert.fail(diag.toString());
        }
        field.click();
        field.setText(value);
    }
}
