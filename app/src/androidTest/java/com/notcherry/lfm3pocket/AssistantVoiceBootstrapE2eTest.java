package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Real assist-entry gate (replaces the old self-fulfilling version that
 * built the MainActivity intent itself and asserted its own extras).
 *
 * Fires the actual system entry — ACTION_ASSIST at AssistEntryActivity —
 * and asserts the MainActivity that really launches carries the fresh-chat
 * + voice-session request.
 */
@RunWith(AndroidJUnit4.class)
public final class AssistantVoiceBootstrapE2eTest {
    @Test
    public void assistEntryRoutesToFreshChatVoiceSession() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Instrumentation instrumentation =
                InstrumentationRegistry.getInstrumentation();
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                MainActivity.class.getName(), null, false);
        try {
            Intent assist = new Intent(Intent.ACTION_ASSIST)
                    .addCategory(Intent.CATEGORY_DEFAULT)
                    .setClass(context, AssistEntryActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(assist);

            Activity activity = monitor.waitForActivityWithTimeout(10000);
            assertNotNull("AssistEntryActivity must route into MainActivity",
                    activity);
            // MainActivity consumes and removes both extras, so the proof
            // is the consumed-request state, polled until startup settles.
            MainActivity main = (MainActivity) activity;
            long deadline = System.currentTimeMillis() + 10000;
            while (System.currentTimeMillis() < deadline
                    && !(main.freshChatRequestedFromAssist
                            && main.assistantVoiceSessionLaunchRequested)) {
                instrumentation.waitForIdleSync();
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            assertTrue("MainActivity must consume the fresh-chat request",
                    main.freshChatRequestedFromAssist);
            assertTrue("MainActivity must consume the voice-session request",
                    main.assistantVoiceSessionLaunchRequested);
            activity.finish();
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }
}
