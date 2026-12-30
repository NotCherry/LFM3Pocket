package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertNotNull;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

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

    /**
     * Settings are screens now: a list of section rows, one section screen
     * per row. Returns to the list via the section screen's back row;
     * leaving Settings entirely is the bottom navigation's job.
     */
    static void backToSettingsList(UiDevice device, String pkg, long timeoutMs) {
        UiObject2 back = device.findObject(By.res(pkg, "settings_back").enabled(true));
        if (back == null) return;
        try {
            back.click();
        } catch (androidx.test.uiautomator.StaleObjectException stale) {
            UiObject2 retry = device.wait(
                    Until.findObject(By.res(pkg, "settings_back").enabled(true)), timeoutMs);
            if (retry != null) retry.click();
        }
        device.wait(Until.findObject(By.res(pkg, "settings_search_input")), timeoutMs);
        device.waitForIdle(250);
    }

    static void scrollToViewId(ActivityScenario<MainActivity> scenario, UiDevice device, int viewId) {
        if (!isViewShown(scenario, viewId)) {
            String pkg = packageName(scenario);
            backToSettingsList(device, pkg, 6000L);
            String heading = sectionHeadingForView(scenario, viewId);
            if (heading != null) {
                if (!isRowShown(scenario, heading)) {
                    // A leftover search query filters the row out of the list.
                    setSearchQuery(scenario, device, pkg, "");
                }
                clickSectionRow(scenario, device, pkg, heading, 6000L);
            }
        }
        scrollViewIntoPlace(scenario, viewId);
        device.waitForIdle(250);
    }

    private static void scrollViewIntoPlace(ActivityScenario<MainActivity> scenario, int viewId) {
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
                // Target is outside the ScrollView (e.g. sticky footer); nothing to scroll.
            }
        });
    }

    private static String packageName(ActivityScenario<MainActivity> scenario) {
        final String[] pkgHolder = { null };
        scenario.onActivity(activity -> pkgHolder[0] = activity.getPackageName());
        return pkgHolder[0];
    }

    private static boolean isShownChain(View view) {
        View current = view;
        while (current != null) {
            if (current.getVisibility() != View.VISIBLE) return false;
            android.view.ViewParent parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return true;
    }

    private static boolean isViewShown(ActivityScenario<MainActivity> scenario, int viewId) {
        final boolean[] shown = { false };
        scenario.onActivity(activity -> {
            View target = activity.findViewById(viewId);
            shown[0] = target != null && isShownChain(target);
        });
        return shown[0];
    }

    /** Heading of the section card containing the view, or null outside Settings sections. */
    private static String sectionHeadingForView(
            ActivityScenario<MainActivity> scenario, int viewId) {
        final String[] heading = { null };
        scenario.onActivity(activity -> {
            View target = activity.findViewById(viewId);
            View current = target;
            while (current != null) {
                if ("settings_card".equals(current.getTag()) && current instanceof ViewGroup) {
                    View first = ((ViewGroup) current).getChildAt(0);
                    if (first instanceof TextView) {
                        heading[0] = ((TextView) first).getText().toString();
                    }
                    return;
                }
                android.view.ViewParent parent = current.getParent();
                current = parent instanceof View ? (View) parent : null;
            }
        });
        return heading[0];
    }

    private static View findRow(View root, String heading) {
        if (root == null) return null;
        if (("settings_row:" + heading).equals(root.getTag())) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findRow(group.getChildAt(i), heading);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean isRowShown(ActivityScenario<MainActivity> scenario, String heading) {
        final boolean[] shown = { false };
        scenario.onActivity(activity -> {
            View row = findRow(activity.getWindow().getDecorView(), heading);
            shown[0] = row != null && isShownChain(row);
        });
        return shown[0];
    }

    private static List<String> visibleRowHeadings(ActivityScenario<MainActivity> scenario) {
        final List<String> headings = new ArrayList<>();
        scenario.onActivity(activity ->
                collectRowHeadings(activity.getWindow().getDecorView(), headings));
        return headings;
    }

    private static void collectRowHeadings(View view, List<String> out) {
        if (view == null) return;
        Object tag = view.getTag();
        if (tag instanceof String && ((String) tag).startsWith("settings_row:")
                && isShownChain(view)) {
            out.add(((String) tag).substring("settings_row:".length()));
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectRowHeadings(group.getChildAt(i), out);
            }
        }
    }

    /** Opens one section screen by tapping its real list row. */
    private static void clickSectionRow(
            ActivityScenario<MainActivity> scenario,
            UiDevice device,
            String pkg,
            String heading,
            long timeoutMs) {
        String description = titleCase(heading);
        for (int attempt = 0; attempt < 4; attempt++) {
            scenario.onActivity(activity -> {
                ScrollView scroll = activity.findViewById(R.id.model_configuration_scroll);
                View row = findRow(activity.getWindow().getDecorView(), heading);
                if (scroll == null || row == null) return;
                Rect rect = new Rect(0, 0, row.getWidth(), row.getHeight());
                try {
                    scroll.offsetDescendantRectToMyCoords(row, rect);
                    scroll.scrollTo(0, Math.max(0, rect.top - scroll.getPaddingTop()));
                } catch (IllegalArgumentException ignored) {
                    scroll.scrollTo(0, 0);
                }
            });
            device.waitForIdle(250);
            UiObject2 row = device.wait(Until.findObject(By.desc(description)), timeoutMs);
            assertNotNull("Expected settings section row: " + description, row);
            try { Thread.sleep(300L); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            android.graphics.Point center = row.getVisibleCenter();
            device.click(center.x, center.y);
            device.waitForIdle(400);
            if (device.findObject(By.res(pkg, "settings_back")) != null) return;
        }
    }

    private static String titleCase(String heading) {
        String lower = heading.toLowerCase(java.util.Locale.getDefault());
        if (lower.isEmpty()) return lower;
        String titled = Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
        return titled.replaceAll("(?i)\\bmcp\\b", "MCP");
    }

    /** Types into the real Settings search, which filters the section rows. */
    private static void setSearchQuery(
            ActivityScenario<MainActivity> scenario, UiDevice device, String pkg, String query) {
        UiObject2 field = device.wait(
                Until.findObject(By.res(pkg, "settings_search_input")), 6000L);
        if (field == null) return;
        field.click();
        field.setText(query);
        device.waitForIdle(300);
        // Hide the IME deterministically so it cannot cover the row tap;
        // pressBack in the list would leave the activity instead.
        scenario.onActivity(activity -> {
            View input = activity.findViewById(R.id.settings_search_input);
            if (input == null) return;
            InputMethodManager ime = (InputMethodManager)
                    activity.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (ime != null) ime.hideSoftInputFromWindow(input.getWindowToken(), 0);
            input.clearFocus();
        });
        device.waitForIdle(250);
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

        UiObject2 onCurrentScreen = scanScrollForSelector(scenario, device, selector);
        if (onCurrentScreen != null) return onCurrentScreen;

        // Search filters the list rows to sections containing the text;
        // open each candidate section screen until the text is on screen.
        String pkg = packageName(scenario);
        backToSettingsList(device, pkg, Math.min(timeoutMs, 6000L));
        setSearchQuery(scenario, device, pkg, text);
        List<String> headings = visibleRowHeadings(scenario);
        if (headings.isEmpty()) {
            setSearchQuery(scenario, device, pkg, "");
            headings = visibleRowHeadings(scenario);
        }
        for (String heading : headings) {
            clickSectionRow(scenario, device, pkg, heading, Math.min(timeoutMs, 6000L));
            UiObject2 found = scanScrollForSelector(scenario, device, selector);
            if (found != null) return found;
            backToSettingsList(device, pkg, Math.min(timeoutMs, 6000L));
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
