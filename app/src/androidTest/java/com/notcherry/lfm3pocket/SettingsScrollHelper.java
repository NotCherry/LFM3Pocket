package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertNotNull;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;
import android.widget.ScrollView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

/**
 * Deterministic, fast ScrollView helper for Settings UI E2E tests.
 *
 * <p>UiAutomator's {@code UiScrollable.scrollIntoView} performs up to 30 slow 55-step touch swipes
 * on the long Settings {@link ScrollView} (often 15-35s per call). Scrolling the real ScrollView
 * directly keeps all UiDevice click, text-entry, and accessibility assertions intact in
 * milliseconds.
 */
final class SettingsScrollHelper {
    private SettingsScrollHelper() {}

    /** Opens Settings via the constant bottom navigation if not already open. */
    static void openSettings(UiDevice device, String pkg, long timeoutMs) {
        if (device.findObject(By.res(pkg, "model_configuration_scroll")) != null) return;
        // The nav node is recomposed on status paints; a found node can go
        // stale before the click lands, so re-find and retry bounded.
        for (int attempt = 0; attempt < 4; attempt++) {
            UiObject2 tab = device.wait(
                    Until.findObject(By.res(pkg, "home_settings")), timeoutMs);
            if (tab == null) break;
            try {
                tab.click();
            } catch (androidx.test.uiautomator.StaleObjectException stale) {
                continue;
            }
            if (device.wait(Until.findObject(
                    By.res(pkg, "model_configuration_scroll")), 3000) != null) return;
        }
        UiObject2 overflow = device.wait(Until.findObject(By.res(pkg, "chat_overflow").enabled(true)), timeoutMs);
        assertNotNull("Expected chat_overflow control", overflow);
        overflow.click();
        String settingsTitle = InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getString(R.string.settings_title);
        UiObject2 settingsItem = device.wait(Until.findObject(By.text(settingsTitle)), timeoutMs);
        assertNotNull("Expected Settings item in chat overflow menu", settingsItem);
        settingsItem.click();
        assertNotNull("Settings did not open",
                device.wait(Until.findObject(By.res(pkg, "model_configuration_scroll")), timeoutMs));
    }

    /**
     * Types into the Compose composer and returns the enabled Send control.
     * UiAutomator setText on the unfocused BasicTextField occasionally drops
     * the edit (Send stays quiet until text exists), so focus first and
     * re-set bounded until Send actually enables.
     */
    static UiObject2 typeIntoChat(UiDevice device, String pkg, String text, long timeoutMs) {
        for (int attempt = 0; attempt < 3; attempt++) {
            UiObject2 input = device.wait(Until.findObject(By.res(pkg, "chat_input")), timeoutMs);
            assertNotNull("Expected chat_input control", input);
            input.click();
            input.setText(text);
            UiObject2 send = device.wait(
                    Until.findObject(By.res(pkg, "chat_send").enabled(true)), 4000);
            if (send != null) return send;
        }
        UiObject2 send = device.wait(
                Until.findObject(By.res(pkg, "chat_send").enabled(true)), timeoutMs);
        assertNotNull("Expected enabled control: chat_send", send);
        return send;
    }

    /** Expands the collapsible chat attachment tray (Photo, Camera, Document) if currently collapsed. */
    static void openAttachTray(UiDevice device, String pkg, long timeoutMs) {
        if (device.findObject(By.res(pkg, "chat_photo")) != null) return;
        UiObject2 toggle = device.wait(Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)), timeoutMs);
        assertNotNull("Expected chat_attach_toggle control", toggle);
        toggle.click();
        assertNotNull("Attachment tray did not expand",
                device.wait(Until.findObject(By.res(pkg, "chat_photo")), timeoutMs));
    }

    /** Switches Settings between Normal and Advanced modes via the real segmented switcher. */
    static void selectSettingsMode(
            ActivityScenario<MainActivity> scenario,
            UiDevice device,
            String pkg,
            boolean advanced,
            long timeoutMs) {
        int viewId = advanced ? R.id.settings_mode_advanced : R.id.settings_mode_normal;
        if (scenario != null) {
            scenario.onActivity(activity -> {
                ScrollView scroll = activity.findViewById(R.id.model_configuration_scroll);
                View target = activity.findViewById(viewId);
                if (scroll == null) return;
                if (target != null) {
                    Rect rect = new Rect(0, 0, target.getWidth(), target.getHeight());
                    try {
                        scroll.offsetDescendantRectToMyCoords(target, rect);
                        scroll.scrollTo(0, Math.max(0, rect.top - scroll.getPaddingTop()));
                        return;
                    } catch (IllegalArgumentException ignored) { }
                }
                scroll.scrollTo(0, 0);
            });
            device.waitForIdle(250);
        }
        String id = advanced ? "settings_mode_advanced" : "settings_mode_normal";
        // Small API 35 AVD (320x640dp): a single tab click can miss while the
        // ScrollView settles, leaving the target group GONE. Retry bounded
        // and verify the group actually became visible.
        for (int attempt = 0; attempt < 4; attempt++) {
            UiObject2 tab = device.wait(Until.findObject(By.res(pkg, id).enabled(true)), timeoutMs);
            assertNotNull("Expected settings mode button: " + id, tab);
            device.waitForIdle(250);
            try { Thread.sleep(600L); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            android.graphics.Point center = tab.getVisibleCenter();
            device.click(center.x, center.y);
            device.waitForIdle(500);
            if (scenario == null) return;
            final boolean[] visible = { false };
            scenario.onActivity(activity -> {
                View group = activity.findViewById(
                        advanced ? R.id.settings_advanced_group : R.id.settings_normal_group);
                visible[0] = group != null && group.getVisibility() == View.VISIBLE;
            });
            if (visible[0]) return;
        }
    }

    static void scrollToViewId(ActivityScenario<MainActivity> scenario, UiDevice device, int viewId) {
        final Boolean[] switchToAdvanced = { null };
        final String[] pkgHolder = { null };
        scenario.onActivity(activity -> {
            pkgHolder[0] = activity.getPackageName();
            View target = activity.findViewById(viewId);
            if (target == null) return;
            View normalGroup = activity.findViewById(R.id.settings_normal_group);
            View advancedGroup = activity.findViewById(R.id.settings_advanced_group);
            if (isDescendantOf(target, advancedGroup) && advancedGroup.getVisibility() != View.VISIBLE) {
                switchToAdvanced[0] = Boolean.TRUE;
            } else if (isDescendantOf(target, normalGroup) && normalGroup.getVisibility() != View.VISIBLE) {
                switchToAdvanced[0] = Boolean.FALSE;
            }
        });
        if (switchToAdvanced[0] != null && pkgHolder[0] != null) {
            selectSettingsMode(scenario, device, pkgHolder[0], switchToAdvanced[0], 6000L);
        }
        scenario.onActivity(activity -> {
            ScrollView scroll = activity.findViewById(R.id.model_configuration_scroll);
            View target = activity.findViewById(viewId);
            if (scroll == null || target == null) return;
            Rect rect = new Rect(0, 0, target.getWidth(), target.getHeight());
            try {
                scroll.offsetDescendantRectToMyCoords(target, rect);
                int targetY = Math.max(0, rect.top - Math.max(scroll.getHeight() / 5, 24));
                scroll.scrollTo(0, targetY);
            } catch (IllegalArgumentException ignored) {
                // Target is outside the ScrollView (e.g., sticky footer); nothing to scroll.
            }
        });
        device.waitForIdle(250);
    }

    private static boolean isDescendantOf(View view, View ancestor) {
        if (view == null || ancestor == null) return false;
        android.view.ViewParent parent = view.getParent();
        while (parent instanceof View) {
            if (parent == ancestor) return true;
            parent = parent.getParent();
        }
        return false;
    }

    static UiObject2 scrollToText(
            ActivityScenario<MainActivity> scenario,
            UiDevice device,
            String text,
            boolean exact,
            long timeoutMs) {
        BySelector selector = exact ? By.text(text) : By.textContains(text);
        UiObject2 existing = findInsideScrollViewport(scenario, device, selector);
        if (existing != null) return existing;

        UiObject2 inCurrentMode = scanScrollForSelector(scenario, device, selector);
        if (inCurrentMode != null) return inCurrentMode;

        // If the text lives in the other Settings mode (Normal vs. Advanced), switch via the real UI tab.
        final boolean[] currentlyAdvanced = { false };
        final String[] pkgHolder = { null };
        scenario.onActivity(activity -> {
            pkgHolder[0] = activity.getPackageName();
            View adv = activity.findViewById(R.id.settings_advanced_group);
            currentlyAdvanced[0] = adv != null && adv.getVisibility() == View.VISIBLE;
        });
        if (pkgHolder[0] != null) {
            selectSettingsMode(scenario, device, pkgHolder[0], !currentlyAdvanced[0], Math.min(timeoutMs, 6000L));
            UiObject2 inOtherMode = scanScrollForSelector(scenario, device, selector);
            if (inOtherMode != null) return inOtherMode;
        }

        long deadline = SystemClock.uptimeMillis() + Math.max(timeoutMs, 1000L);
        do {
            UiObject2 found = scanScrollForSelector(scenario, device, selector);
            if (found != null) return found;
            SystemClock.sleep(150);
        } while (SystemClock.uptimeMillis() < deadline);
        return device.findObject(selector);
    }

    private static UiObject2 scanScrollForSelector(
            ActivityScenario<MainActivity> scenario,
            UiDevice device,
            BySelector selector) {
        final int[] metrics = new int[2];
        scenario.onActivity(activity -> {
            ScrollView scroll = activity.findViewById(R.id.model_configuration_scroll);
            if (scroll == null) return;
            metrics[0] = scroll.getHeight();
            View child = scroll.getChildCount() > 0 ? scroll.getChildAt(0) : null;
            metrics[1] = child == null ? 0 : child.getHeight();
        });
        int viewHeight = Math.max(metrics[0], 200);
        int maxScroll = Math.max(0, metrics[1] - viewHeight);
        int step = Math.max(120, (viewHeight * 2) / 3);
        for (int y = 0; ; y = Math.min(maxScroll, y + step)) {
            final int scrollY = y;
            scenario.onActivity(activity -> {
                ScrollView scroll = activity.findViewById(R.id.model_configuration_scroll);
                if (scroll != null) scroll.scrollTo(0, scrollY);
            });
            device.waitForIdle(150);
            UiObject2 found = findInsideScrollViewport(scenario, device, selector);
            if (found != null) return found;
            if (y >= maxScroll) break;
        }
        return null;
    }

    static UiObject2 scrollToTextContains(
            ActivityScenario<MainActivity> scenario,
            UiDevice device,
            String text,
            long timeoutMs) {
        return scrollToText(scenario, device, text, false, timeoutMs);
    }

    private static UiObject2 findInsideScrollViewport(
            ActivityScenario<MainActivity> scenario,
            UiDevice device,
            BySelector selector) {
        UiObject2 match = device.findObject(selector);
        if (match == null) return null;
        Rect matchBounds = match.getVisibleBounds();
        if (matchBounds == null || matchBounds.height() <= 0 || matchBounds.width() <= 0) {
            return null;
        }
        final Rect scrollBounds = new Rect();
        scenario.onActivity(activity -> {
            ScrollView scroll = activity.findViewById(R.id.model_configuration_scroll);
            if (scroll != null && scroll.getWidth() > 0 && scroll.getHeight() > 0) {
                int[] loc = new int[2];
                scroll.getLocationOnScreen(loc);
                scrollBounds.set(loc[0], loc[1], loc[0] + scroll.getWidth(), loc[1] + scroll.getHeight());
            }
        });
        if (scrollBounds.isEmpty()) return match;
        int centerY = matchBounds.centerY();
        if (centerY >= scrollBounds.top && centerY <= scrollBounds.bottom) {
            return match;
        }
        return null;
    }
}
