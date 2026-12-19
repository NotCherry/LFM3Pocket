package com.notcherry.lfm3pocket;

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

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;

/**
 * Black-box Compose navigation smoke, running with the same injected fake model.
 * The legacy Java chat still handles all model lifecycle and JNI production work.
 */
@RunWith(AndroidJUnit4.class)
public final class ComposeHostE2eTest {
    private static final long TIMEOUT_MS = 12000L;
    private UiDevice device;
    private String packageName;
    private TestLfm3PocketApplication app;

    @Before public void prepare() throws IOException {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        packageName = context.getPackageName();
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();

        // The real Java MainActivity restores the chosen model path on startup.
        // Injected fake never reads these fixture metadata or loads JNI.
        File path = new File(context.getFilesDir(), "compose-host-e2e.gguf");
        TestGgufFixtures.model(path);
        assertTrue(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .edit().clear().putString("model", path.getAbsolutePath())
                .putBoolean("search_enabled", false).commit());
    }

    @Test public void launcherNavigationOpensExistingLegacyChatWithInjectedModel() {
        try (ActivityScenario<ComposeHostActivity> scenario =
                     ActivityScenario.launch(ComposeHostActivity.class)) {
            UiObject2 open = device.wait(
                    Until.findObject(By.text("Open chat")), TIMEOUT_MS);
            assertNotNull("Compose home must expose Open chat", open);
            open.click();

            UiObject2 ready = device.wait(Until.findObject(
                    By.res(packageName, "chat_attach_toggle").enabled(true)), TIMEOUT_MS);
            assertNotNull("Existing Java chat must become usable", ready);
            assertTrue("Expected existing Java Activity to use injected fake model",
                    app.scriptedEngine().loadedPath().endsWith("compose-host-e2e.gguf"));
            SettingsScrollHelper.typeIntoChat(
                    device, packageName, "Compose navigation test", TIMEOUT_MS);
            // Send is quiet until text exists (batch 2); now it must enable.
            device.wait(Until.findObject(
                    By.res(packageName, "chat_send").enabled(true)), TIMEOUT_MS).click();
            assertNotNull("Existing chat must stream via test inference engine",
                    device.wait(Until.findObject(
                            By.res(packageName, "chat_transcript")
                              .textContains("FAKE_STREAM_BEGIN")), TIMEOUT_MS));
            device.wait(Until.findObject(
                    By.res(packageName, "chat_stop").enabled(true)), TIMEOUT_MS).click();
        }
    }

    /**
     * Skeleton batch 1b (POCO audit 2026-12-19): the Tasks tab must be a
     * real screen. Tapping it from Home and from Chat changes the
     * screen to the numbered recipe list with no composer.
     */
    @Test public void tasksTabOpensFromHomeAndFromChat() {
        try (ActivityScenario<ComposeHostActivity> scenario =
                     ActivityScenario.launch(ComposeHostActivity.class)) {
            assertNotNull("Compose home must load",
                    device.wait(Until.findObject(By.text("Hanami")), TIMEOUT_MS));
            UiObject2 tasksTab = device.wait(
                    Until.findObject(By.res(packageName, "nav_tasks")), TIMEOUT_MS);
            assertNotNull("Bottom navigation must expose the Tasks tab", tasksTab);
            android.graphics.Point center = tasksTab.getVisibleCenter();
            device.click(center.x, center.y);
            assertNotNull("Tasks tab from Home must open the Tasks screen",
                    device.wait(Until.findObject(By.text("What shall we do?")), TIMEOUT_MS));
            assertNotNull("Tasks screen must list numbered recipes",
                    device.findObject(By.text("01")));
            assertTrue("Tasks screen must not carry a composer",
                    device.findObject(By.res(packageName, "chat_input")) == null);

            UiObject2 chatTab = device.findObject(By.res(packageName, "nav_chat"));
            assertNotNull(chatTab);
            center = chatTab.getVisibleCenter();
            device.click(center.x, center.y);
            UiObject2 open = device.wait(
                    Until.findObject(By.text("Open chat")), TIMEOUT_MS);
            assertNotNull("Chat tab must return Home with Open chat", open);
            open.click();
            assertNotNull("Chat must become usable",
                    device.wait(Until.findObject(
                            By.res(packageName, "chat_attach_toggle").enabled(true)), TIMEOUT_MS));
            UiObject2 tasksFromChat = device.wait(
                    Until.findObject(By.res(packageName, "nav_tasks")), TIMEOUT_MS);
            assertNotNull("Chat bottom navigation must expose the Tasks tab", tasksFromChat);
            center = tasksFromChat.getVisibleCenter();
            device.click(center.x, center.y);
            assertNotNull("Tasks tab from Chat must open the Tasks screen",
                    device.wait(Until.findObject(By.text("What shall we do?")), TIMEOUT_MS));
            // Return Home inside the same host so ActivityScenario
            // closes a live activity (the cross-activity CLEAR_TOP
            // above already popped Chat).
            UiObject2 homeTab = device.findObject(By.res(packageName, "nav_chat"));
            assertNotNull(homeTab);
            center = homeTab.getVisibleCenter();
            device.click(center.x, center.y);
            assertNotNull("Chat tab must return Home",
                    device.wait(Until.findObject(By.text("Hanami")), TIMEOUT_MS));
        }
    }

    @Test public void composeAboutRouteCanReturnHome() {
        try (ActivityScenario<ComposeHostActivity> scenario =
                     ActivityScenario.launch(ComposeHostActivity.class)) {
            assertNotNull("Compose home must load before scrolling to About",
                    device.wait(Until.findObject(By.text("Hanami")), TIMEOUT_MS));
            UiObject2 back = null;
            StringBuilder diag = new StringBuilder();
            for (int attempt = 0; attempt < 4 && back == null; attempt++) {
                UiObject2 about = scrollHomeUntilVisible("home_about");
                assertNotNull("About entry must be reachable by scrolling home", about);
                device.waitForIdle(1000L);
                try { Thread.sleep(1200L); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                UiObject2 label = device.findObject(By.text("About offline mode"));
                UiObject2 target = label != null ? label : about;
                diag.append(" attempt=").append(attempt)
                        .append(" bounds=").append(target.getVisibleBounds())
                        .append(" clickable=").append(target.isClickable())
                        .append(" enabled=").append(target.isEnabled())
                        .append(" display=").append(device.getDisplayWidth())
                        .append("x").append(device.getDisplayHeight());
                android.graphics.Point center = target.getVisibleCenter();
                device.click(center.x, center.y);
                back = device.wait(
                        Until.findObject(By.text("Back to home")), 3000L);
                diag.append(" homeStillThere=")
                        .append(device.findObject(By.text("Hanami")) != null);
            }
            assertNotNull("Compose navigation route was not displayed:" + diag, back);
            back.click();
            assertNotNull("Compose back stack did not return to home",
                    device.wait(Until.findObject(By.text("Hanami")), TIMEOUT_MS));
        }
    }

    /**
     * The API 35 nightly AVD is 320x640dp, so the About entry sits below the
     * fold of the scrollable home column and UiAutomator cannot find it until
     * scrolled into view. Swipe up (bounded) until the target is visible.
     */
    private UiObject2 scrollHomeUntilVisible(String resourceId) {
        int width = device.getDisplayWidth();
        int height = device.getDisplayHeight();
        for (int swipe = 0; swipe <= 6; swipe++) {
            UiObject2 target = device.findObject(By.res(packageName, resourceId));
            if (target != null
                    && target.getVisibleBounds().height() > 0
                    && target.getVisibleBounds().top >= 0
                    && target.getVisibleBounds().bottom <= height * 17 / 20) {
                return target;
            }
            device.swipe(width / 2, height * 3 / 4, width / 2, height / 4, 18);
            device.waitForIdle(1000L);
        }
        return device.findObject(By.res(packageName, resourceId));
    }
}
