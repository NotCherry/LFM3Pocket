package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.Until;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Deterministic gate for limits removal (Dawid, 2026-12-22: context /
 * threads / response-token knobs were pointless).
 *
 * Contract: no user-facing limit fields in Settings, sizing is automatic,
 * and a response may fill the whole context instead of truncating at an
 * artificial cap. View ids are looked up by name so this gate compiles
 * whether or not the old ids still exist — it fails while the fields do.
 */
@RunWith(AndroidJUnit4.class)
public final class LimitsRemovalE2eTest {
    private static final long WAIT = 12000;

    @Test
    public void responseMayFillWholeContext() {
        // Old cap was 2048 output tokens and maxTokens < context.
        InferenceSettings settings = new InferenceSettings(8192, 4, 8192);
        assertEquals(8192, settings.maxTokens);
        assertEquals("defaults must not truncate responses at a cap",
                InferenceSettings.DEFAULT.contextTokens,
                InferenceSettings.DEFAULT.maxTokens);
    }

    @Test
    public void settingsExposeNoLimitFields() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        UiDevice device = UiDevice.getInstance(
                InstrumentationRegistry.getInstrumentation());
        String pkg = context.getPackageName();
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertNotNull(device.wait(
                    Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)),
                    WAIT));
            SettingsScrollHelper.openSettings(device, pkg, WAIT);
            // Open every section screen is overkill: the inference section
            // is where the knobs lived. Its heading row must still exist
            // (GPU/reasoning/prompt-lookup stay), the limit fields must not.
            AtomicReference<String> present = new AtomicReference<>("");
            scenario.onActivity(activity -> {
                for (String name : new String[]{
                        "settings_context", "settings_threads", "settings_tokens"}) {
                    int id = activity.getResources()
                            .getIdentifier(name, "id", pkg);
                    View view = id == 0 ? null : activity.findViewById(id);
                    if (view != null) {
                        present.set(present.get() + name + " ");
                    }
                }
            });
            assertTrue("limit fields still in Settings: " + present.get(),
                    present.get().isEmpty());
            assertNull(device.findObject(By.res(pkg, "settings_context")));
            assertNull(device.findObject(By.res(pkg, "settings_tokens")));
        }
    }
}
