package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Rect;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Deterministic gate for the chat overflow ("history popup") defect: the
 * popup menu must actually render its items at a usable, unsquished size
 * and the History item must route to HistoryActivity.
 */
@RunWith(AndroidJUnit4.class)
public final class HistoryPopupE2eTest {
    private static final long WAIT = 12000;

    @Test
    public void overflowPopupShowsHistoryItemAndRoutes() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Instrumentation instrumentation =
                InstrumentationRegistry.getInstrumentation();
        UiDevice device = UiDevice.getInstance(instrumentation);
        String pkg = context.getPackageName();
        float density = context.getResources().getDisplayMetrics().density;

        Instrumentation.ActivityMonitor historyMonitor =
                new Instrumentation.ActivityMonitor(
                        HistoryActivity.class.getName(), null, true);
        instrumentation.addMonitor(historyMonitor);
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            UiObject2 overflow = device.wait(
                    Until.findObject(By.res(pkg, "chat_overflow").enabled(true)),
                    WAIT);
            assertNotNull("chat overflow button missing", overflow);
            overflow.click();

            String historyLabel = context.getString(R.string.history);
            UiObject2 historyItem = device.wait(
                    Until.findObject(By.text(historyLabel)), WAIT);
            assertNotNull("History item missing from overflow popup",
                    historyItem);
            // Measure the menu row, not just its text line: the squish
            // defect collapsed the row itself.
            UiObject2 row = historyItem.getParent();
            Rect bounds = row != null
                    ? row.getVisibleBounds()
                    : historyItem.getVisibleBounds();
            assertTrue("History popup item squished: height=" + bounds.height()
                            + "px at density=" + density,
                    bounds.height() >= 40 * density);
            assertTrue("History popup item squished: width=" + bounds.width()
                            + "px at density=" + density,
                    bounds.width() >= 72 * density);
            // Every popup item must be present, not clipped away.
            assertNotNull("Switch model item missing from overflow popup",
                    device.findObject(
                            By.text(context.getString(R.string.switch_model_menu))));
            assertNotNull("Settings item missing from overflow popup",
                    device.findObject(
                            By.text(context.getString(R.string.settings_title))));

            historyItem.click();
            long deadline = System.currentTimeMillis() + WAIT;
            while (System.currentTimeMillis() < deadline
                    && historyMonitor.getHits() == 0) {
                device.waitForIdle(200);
            }
            assertTrue("History popup item must open HistoryActivity",
                    historyMonitor.getHits() > 0);
        } finally {
            instrumentation.removeMonitor(historyMonitor);
        }
    }
}
