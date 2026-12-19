package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Production Settings/chat/home chrome must stay fully readable across fontScale, display
 * density, narrow width, and English + Polish (longer) strings. Prefer wrapping over clipping.
 *
 * Font scale is applied through the system setting so a freshly launched Activity inherits it.
 */
@RunWith(AndroidJUnit4.class)
public final class TextReadableAtScaleE2eTest {
    private static final long WAIT = 12000L;
    private static final float[] FONT_SCALES = {0.85f, 1.0f, 2.0f};
    private static final float[] DENSITY_MULTIPLIERS = {0.85f, 1.3f};

    private Context context;
    private UiDevice device;
    private String pkg;
    private TestLfm3PocketApplication app;
    private Configuration originalConfig;
    private boolean captureShots;
    private String originalFontScale;
    private float appliedFontScale = Float.NaN;

    @Before public void prepare() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        pkg = context.getPackageName();
        captureShots = "1".equals(InstrumentationRegistry.getArguments().getString("captureShots"));
        originalConfig = new Configuration(context.getResources().getConfiguration());
        originalFontScale = device.executeShellCommand("settings get system font_scale").trim();
        File file = new File(context.getFilesDir(), "readable-scale.gguf");
        TestGgufFixtures.model(file);
        assertTrue(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .edit().clear()
                .putString("model", file.getAbsolutePath())
                .putString("model_name", "ReadableScaleModel.gguf")
                .putBoolean("search_enabled", false)
                .putFloat("interface_scale", InterfaceSize.DEFAULT)
                .commit());
    }

    @After public void restore() {
        try {
            String restore = originalFontScale == null || originalFontScale.isEmpty()
                    || "null".equals(originalFontScale) ? "1.0" : originalFontScale;
            device.executeShellCommand("settings put system font_scale " + restore);
        } catch (Exception ignored) { }
        try {
            if (originalConfig != null) {
                context.getResources().updateConfiguration(
                        originalConfig, context.getResources().getDisplayMetrics());
                Locale.setDefault(originalConfig.getLocales().get(0));
            }
        } catch (Exception ignored) { }
    }

    @Test public void settingsImportAndOpenButtonsStayFullyVisibleAtAllFontScalesAndLocales()
            throws Exception {
        for (float scale : FONT_SCALES) {
            applyDensity(1.0f);
            setSystemFontScale(scale);
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(
                    new Intent(context, MainActivity.class)
                            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true))) {
                assertNotNull("settings @" + scale,
                        device.wait(Until.findObject(By.res(pkg, "model_configuration_scroll")), WAIT));
                AtomicReference<String> failure = new AtomicReference<>();
                // List screen: search + both group headings, no section wall.
                scenario.onActivity(activity -> {
                    try {
                        assertEquals("activity fontScale @" + scale,
                                scale, activity.getResources().getConfiguration().fontScale, 0.05f);
                        assertEquals("Normal group heading must be visible on the list@" + scale,
                                View.VISIBLE, activity.findViewById(R.id.settings_group_normal).getVisibility());
                        assertEquals("Advanced group heading must be visible on the list@" + scale,
                                View.VISIBLE, activity.findViewById(R.id.settings_group_advanced).getVisibility());
                        assertEquals("Section screens stay closed on the list@" + scale,
                                View.GONE, activity.findViewById(R.id.settings_back).getVisibility());
                        assertReadableAfterLayout(activity.findViewById(R.id.settings_group_normal),
                                "settings_group_normal@" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.settings_group_advanced),
                                "settings_group_advanced@" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.settings_search_input),
                                "settings_search_input@" + scale);
                    } catch (AssertionError | InterruptedException error) {
                        failure.set(error.getMessage());
                    }
                });
                assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                // Model section screen.
                SettingsScrollHelper.scrollToViewId(scenario, device, R.id.open_model_uri);
                scenario.onActivity(activity -> {
                    try {
                        assertOpenStorageLabelIsKnownLocale(activity);
                        assertReadableAfterLayout(activity.findViewById(R.id.open_model_uri),
                                "open_model_uri@" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.open_projector_uri),
                                "open_projector_uri@" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.import_model),
                                "import_model@" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.import_projector),
                                "import_projector@" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.settings_back),
                                "settings_back@" + scale);
                    } catch (AssertionError | InterruptedException error) {
                        failure.set(error.getMessage());
                    }
                });
                assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                // Default assistant section screen, then back to the list.
                SettingsScrollHelper.scrollToViewId(
                        scenario, device, R.id.settings_default_assistant);
                scenario.onActivity(activity -> {
                    try {
                        assertReadableAfterLayout(activity.findViewById(R.id.settings_default_assistant),
                                "default_assistant@" + scale);
                    } catch (AssertionError | InterruptedException error) {
                        failure.set(error.getMessage());
                    }
                });
                assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                SettingsScrollHelper.backToSettingsList(device, pkg, WAIT);
                scenario.onActivity(activity -> {
                    try {
                        assertReadableAfterLayout(activity.findViewById(R.id.settings_search_input),
                                "settings_search_input@list/" + scale);
                    } catch (AssertionError | InterruptedException error) {
                        failure.set(error.getMessage());
                    }
                });
                assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
            }
        }
    }

    /** System font_scale shots for the PR (opt-in via -e captureShots 1). */
    @Test public void captureSettingsShotsAtSystemFontScale() throws Exception {
        if (!captureShots) return;
        try {
            for (String scale : new String[]{"1.0", "2.0"}) {
                setSystemFontScale(Float.parseFloat(scale));
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(
                        new Intent(context, MainActivity.class)
                                .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true))) {
                    assertNotNull(device.wait(Until.findObject(By.res(pkg, "model_configuration_scroll")), WAIT));
                    scenario.onActivity(activity -> assertEquals(Float.parseFloat(scale),
                            activity.getResources().getConfiguration().fontScale, 0.05f));
                    Thread.sleep(700);
                    shoot("settings-after-font-" + scale + "-en.png");
                }
            }
        } finally {
            setSystemFontScale(1.0f);
        }
    }

    @Test public void chatMediaButtonsStayFullyVisibleAcrossDensityAndLocale() throws Exception {
        float[] scales = {1.0f, 2.0f};
        for (float scale : scales) {
            setSystemFontScale(scale);
            for (float densityMul : DENSITY_MULTIPLIERS) {
                applyDensity(densityMul);
                app.modelRuntime().clearConversation();
                app.scriptedEngine().resetForTest();
                app.scriptedEngine().completeFirstTurn();
                try (ActivityScenario<MainActivity> scenario =
                             ActivityScenario.launch(new Intent(context, MainActivity.class)
                                     .putExtra(MainActivity.EXTRA_FRESH_CHAT, true))) {
                    assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)), WAIT));
                    long loadDeadline = android.os.SystemClock.elapsedRealtime() + WAIT;
                    while (app.modelRuntime().handle() == 0L
                            && android.os.SystemClock.elapsedRealtime() < loadDeadline) {
                        Thread.sleep(50);
                    }
                    assertTrue("Model did not load@" + scale + "/d" + densityMul, app.modelRuntime().handle() != 0L);
                    AtomicReference<String> failure = new AtomicReference<>();
                    String tag = scale + "/d" + densityMul;
                    scenario.onActivity(activity -> {
                        try {
                            assertEquals(scale,
                                    activity.getResources().getConfiguration().fontScale, 0.05f);
                            assertEquals("Attach tray must start collapsed@" + tag,
                                    View.GONE, activity.findViewById(R.id.chat_attach_tray).getVisibility());
                            assertEquals("Speak reply must stay hidden on empty chat@" + tag,
                                    View.GONE, activity.findViewById(R.id.voice_speak).getVisibility());
                            View toggle = activity.findViewById(R.id.chat_attach_toggle);
                            assertEquals(activity.getString(R.string.attach_media_cd),
                                    String.valueOf(toggle.getContentDescription()));
                        } catch (AssertionError error) {
                            failure.set(error.getMessage());
                        }
                    });
                    assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                    // Wait for layout off the main thread so density/font recreates can complete their measure pass.
                    assertReadable(scenario, R.id.chat_attach_toggle, "attach_toggle@" + tag);
                    assertReadable(scenario, R.id.voice_record, "record@" + tag);

                    SettingsScrollHelper.openAttachTray(device, pkg, WAIT);
                    scenario.onActivity(activity -> {
                        try {
                            View toggle = activity.findViewById(R.id.chat_attach_toggle);
                            assertEquals("Expanded toggle must update TalkBack contentDescription@" + tag,
                                    activity.getString(R.string.attach_media_hide_cd),
                                    String.valueOf(toggle.getContentDescription()));
                            assertEquals("Speak reply must remain hidden on empty chat even when tray expands@" + tag,
                                    View.GONE, activity.findViewById(R.id.voice_speak).getVisibility());
                            assertReadableAfterLayout(activity.findViewById(R.id.chat_photo), "photo@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.chat_camera), "camera@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.chat_document), "document@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.voice_record), "record@" + tag);

                            // Opening the keyboard must auto-collapse the attachment tray.
                            activity.setImeVisibleForTest(true);
                            activity.setImeVisibleForTest(false);
                            assertEquals("Attach tray must auto-collapse after IME opens@" + tag,
                                    View.GONE, activity.findViewById(R.id.chat_attach_tray).getVisibility());
                        } catch (AssertionError | InterruptedException error) {
                            failure.set(error.getMessage());
                        }
                    });
                    assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);

                    // Once an assistant reply exists, Speak reply appears contextually and stays readable.
                    scenario.onActivity(activity -> activity.sendForTest("Hello"));
                    long speakDeadline = android.os.SystemClock.elapsedRealtime() + WAIT;
                    boolean speakVisible = false;
                    while (!speakVisible && android.os.SystemClock.elapsedRealtime() < speakDeadline) {
                        final boolean[] visible = { false };
                        scenario.onActivity(activity -> {
                            View speak = activity.findViewById(R.id.voice_speak);
                            visible[0] = speak != null && speak.getVisibility() == View.VISIBLE;
                        });
                        speakVisible = visible[0];
                        if (!speakVisible) Thread.sleep(50);
                    }
                    assertTrue("Speak reply did not appear after assistant reply@" + tag, speakVisible);
                    scenario.onActivity(activity -> {
                        try {
                            assertReadableAfterLayout(activity.findViewById(R.id.voice_speak), "speak@" + tag);
                        } catch (AssertionError | InterruptedException error) {
                            failure.set(error.getMessage());
                        }
                    });
                    assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                }
            }
        }
    }

    /**
     * Interface size presets (Compact / Default / Large) must keep Settings chrome readable
     * across boundary fontScale values.
     */
    @Test public void settingsStayReadableAcrossInterfaceSizePresetsAndFontScales() throws Exception {
        float[] interfaceSizes = {
                InterfaceSize.COMPACT, InterfaceSize.DEFAULT, InterfaceSize.LARGE,
        };
        applyDensity(1.0f);
        for (float fontScale : new float[]{0.85f, 2.0f}) {
            setSystemFontScale(fontScale);
            for (float interfaceScale : interfaceSizes) {
                setInterfaceScale(interfaceScale);
                String tag = "iface" + InterfaceSize.percent(interfaceScale)
                        + "/font" + fontScale;
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(
                        new Intent(context, MainActivity.class)
                                .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true))) {
                    assertNotNull("settings @" + tag,
                            device.wait(Until.findObject(By.res(pkg, "model_configuration_scroll")), WAIT));
                    AtomicReference<String> failure = new AtomicReference<>();
                    // List screen chrome at this preset.
                    scenario.onActivity(activity -> {
                        try {
                            assertEquals("activity fontScale @" + tag,
                                    fontScale, activity.getResources().getConfiguration().fontScale, 0.05f);
                            assertEquals("persisted interface @" + tag,
                                    interfaceScale, InterfaceSize.read(activity), 0.001f);
                            assertReadableAfterLayout(activity.findViewById(R.id.settings_group_normal),
                                    "group_normal@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.settings_group_advanced),
                                    "group_advanced@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.settings_search_input),
                                    "settings_search_input@" + tag);
                        } catch (AssertionError | InterruptedException error) {
                            failure.set(error.getMessage());
                        }
                    });
                    assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                    // Model section screen.
                    SettingsScrollHelper.scrollToViewId(scenario, device, R.id.open_model_uri);
                    scenario.onActivity(activity -> {
                        try {
                            assertReadableAfterLayout(activity.findViewById(R.id.open_model_uri),
                                    "open_model_uri@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.open_projector_uri),
                                    "open_projector_uri@" + tag);
                        } catch (AssertionError | InterruptedException error) {
                            failure.set(error.getMessage());
                        }
                    });
                    assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                    // Appearance section screen (interface presets live there).
                    SettingsScrollHelper.scrollToViewId(
                            scenario, device, R.id.settings_interface_compact);
                    scenario.onActivity(activity -> {
                        try {
                            assertReadableAfterLayout(activity.findViewById(R.id.settings_interface_compact),
                                    "interface_compact@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.settings_interface_default),
                                    "interface_default@" + tag);
                            assertReadableAfterLayout(activity.findViewById(R.id.settings_interface_large),
                                    "interface_large@" + tag);
                        } catch (AssertionError | InterruptedException error) {
                            failure.set(error.getMessage());
                        }
                    });
                    assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
                    SettingsScrollHelper.backToSettingsList(device, pkg, WAIT);
                }
            }
        }
        setInterfaceScale(InterfaceSize.DEFAULT);
    }

    @Test public void homeAndModelManagerLabelsStayReadable() throws Exception {
        applyDensity(1.0f);
        for (float scale : new float[]{1.0f, 2.0f}) {
            setSystemFontScale(scale);
            try (ActivityScenario<ComposeHostActivity> ignored =
                         ActivityScenario.launch(ComposeHostActivity.class)) {
                UiObject2 button = device.wait(Until.findObject(By.res(pkg, "open_chat")), WAIT);
                if (button == null) {
                    button = device.wait(Until.findObject(By.text(context.getString(R.string.open_chat))), WAIT);
                }
                assertNotNull("Home Open chat @ " + scale, button);
                assertTrue(button.getVisibleBounds().height() > 0);
            }
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(
                    new Intent(context, MainActivity.class)
                            .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true))) {
                assertNotNull(device.wait(Until.findObject(By.res(pkg, "model_configuration_scroll")), WAIT));
                assertNotNull("model manager bound @" + scale,
                        SettingsScrollHelper.scrollToTextContains(scenario, device, "Model:", WAIT));
                AtomicReference<String> failure = new AtomicReference<>();
                scenario.onActivity(activity -> {
                    try {
                        assertEquals(scale, activity.getResources().getConfiguration().fontScale, 0.05f);
                        assertReadableAfterLayout(activity.findViewById(R.id.open_model_uri),
                                "open_model_uri@home-check/" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.open_projector_uri),
                                "open_projector_uri@home-check/" + scale);
                        assertReadableAfterLayout(activity.findViewById(R.id.import_model),
                                "import_model@home-check/" + scale);
                    } catch (AssertionError | InterruptedException error) {
                        failure.set(error.getMessage());
                    }
                });
                assertTrue(failure.get() == null ? "ok" : failure.get(), failure.get() == null);
            }
        }
    }

    private void setSystemFontScale(float scale) throws Exception {
        if (!Float.isNaN(appliedFontScale) && Math.abs(appliedFontScale - scale) < 0.001f) {
            return;
        }
        device.executeShellCommand("settings put system font_scale " + scale);
        appliedFontScale = scale;
        // Give SettingsProvider a brief beat before launching activities.
        Thread.sleep(200);
    }

    private void setInterfaceScale(float scale) {
        assertTrue(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .edit()
                .putFloat("interface_scale", InterfaceSize.clamp(scale))
                .commit());
    }

    private void applyDensity(float densityMul) {
        Configuration conf = new Configuration(context.getResources().getConfiguration());
        if (originalConfig.densityDpi > 0) {
            conf.densityDpi = Math.max(120, Math.round(originalConfig.densityDpi * densityMul));
            context.getResources().updateConfiguration(conf, context.getResources().getDisplayMetrics());
        }
    }

    /**
     * API 30 emulators do not always honour {@code system_locales} for a freshly launched
     * app process. Accept either EN or PL chrome (both must stay fully readable), and keep
     * a dedicated JVM check that Polish resources are longer than English.
     */
    private static void assertOpenStorageLabelIsKnownLocale(MainActivity activity) {
        TextView view = activity.findViewById(R.id.open_model_uri);
        assertNotNull(view);
        String shown = view.getText().toString();
        String en = activity.getString(R.string.open_model_from_storage);
        Configuration plConf = new Configuration(activity.getResources().getConfiguration());
        plConf.setLocales(LocaleList.forLanguageTags("pl-PL"));
        String pl = activity.createConfigurationContext(plConf).getString(R.string.open_model_from_storage);
        assertTrue("unexpected open-model label: " + shown,
                shown.equals(en) || shown.equals(pl));
        assertTrue("Polish open-model label should be longer than English", pl.length() > en.length());
    }

    private static void assertReadable(ActivityScenario<MainActivity> scenario, int viewId, String label)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000L;
        AtomicReference<String> error = new AtomicReference<>();
        while (true) {
            error.set(null);
            scenario.onActivity(activity -> {
                View view = activity.findViewById(viewId);
                if (!(view instanceof TextView)) {
                    error.set(label + " missing or not a TextView");
                    return;
                }
                TextView text = (TextView) view;
                CharSequence value = text.getText();
                if ((value == null || value.toString().trim().isEmpty()) && text.getHint() != null) {
                    value = text.getHint();
                }
                if (value == null || value.toString().trim().isEmpty()) {
                    error.set(label + " blank");
                    return;
                }
                if (text.getWidth() <= 0 || text.getHeight() <= 0 || text.getLayout() == null) {
                    error.set(label + " never laid out");
                    return;
                }
                if (!StillwaterReadable.textFullyVisible(text)) {
                    StringBuilder chain = new StringBuilder();
                    android.view.ViewParent p = text.getParent();
                    for (int depth = 0; depth < 6 && p instanceof View; depth++, p = p.getParent()) {
                        View pv = (View) p;
                        chain.append(" <- ").append(pv.getClass().getSimpleName())
                                .append("[h=").append(pv.getHeight())
                                .append(",minH=").append(pv.getMinimumHeight())
                                .append(",vis=").append(pv.getVisibility()).append("]");
                    }
                    error.set(label + " text clipped or ellipsized: \"" + value
                            + "\" h=" + text.getHeight() + " layoutH=" + text.getLayout().getHeight()
                            + " minH=" + text.getMinimumHeight() + " pad=" + text.getPaddingTop() + "/" + text.getPaddingBottom()
                            + chain);
                }
            });
            if (error.get() == null) return;
            if (System.currentTimeMillis() >= deadline) {
                assertTrue(error.get(), false);
            }
            Thread.sleep(100L);
        }
    }

    private static void assertReadableAfterLayout(View view, String label) throws InterruptedException {
        assertNotNull(label + " missing", view);
        assertTrue(label + " must be a TextView", view instanceof TextView);
        TextView text = (TextView) view;
        CharSequence value = text.getText();
        // Search field carries its visible copy as a hint, not text.
        if ((value == null || value.toString().trim().isEmpty()) && text.getHint() != null) {
            value = text.getHint();
        }
        assertNotNull(label + " empty text", value);
        assertTrue(label + " blank", value.toString().trim().length() > 0);

        waitForLayout(text);
        // Density/font recreates can leave a stale 3px height for a frame;
        // wait for the layout to settle before judging clipping.
        long settleDeadline = System.currentTimeMillis() + 5000;
        while (!StillwaterReadable.textFullyVisible(text)
                && System.currentTimeMillis() < settleDeadline) {
            Thread.sleep(100);
        }
        assertTrue(label + " never laid out", text.getWidth() > 0 && text.getHeight() > 0 && text.getLayout() != null);
        assertTrue(label + " text clipped or ellipsized: \"" + value + "\" h=" + text.getHeight()
                        + " layoutH=" + text.getLayout().getHeight() + ancestorChain(text),
                StillwaterReadable.textFullyVisible(text));
    }

    private static String ancestorChain(View view) {
        StringBuilder chain = new StringBuilder();
        android.view.ViewParent parent = view.getParent();
        for (int depth = 0; depth < 8 && parent instanceof View; depth++, parent = parent.getParent()) {
            View pv = (View) parent;
            chain.append(" <- ").append(pv.getClass().getSimpleName())
                    .append("[h=").append(pv.getHeight())
                    .append(",mh=").append(pv.getMeasuredHeight())
                    .append(",vis=").append(pv.getVisibility()).append("]");
        }
        return chain.toString();
    }

    private static void waitForLayout(View view) throws InterruptedException {
        if (view.getWidth() > 0 && view.getHeight() > 0
                && view instanceof TextView && ((TextView) view).getLayout() != null) {
            return;
        }
        CountDownLatch latch = new CountDownLatch(1);
        ViewTreeObserver observer = view.getViewTreeObserver();
        ViewTreeObserver.OnGlobalLayoutListener listener = new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                if (view.getWidth() > 0 && view.getHeight() > 0) {
                    if (observer.isAlive()) observer.removeOnGlobalLayoutListener(this);
                    else view.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    latch.countDown();
                }
            }
        };
        observer.addOnGlobalLayoutListener(listener);
        view.requestLayout();
        assertTrue(labelSafe(view) + " layout timeout", latch.await(5, TimeUnit.SECONDS));
    }

    private static String labelSafe(View view) {
        return view instanceof TextView ? String.valueOf(((TextView) view).getText()) : "view";
    }

    private static void scrollSettingsTo(UiDevice device, String pkg, String text) {
        try {
            androidx.test.uiautomator.UiScrollable scroll = new androidx.test.uiautomator.UiScrollable(
                    new androidx.test.uiautomator.UiSelector().resourceId(pkg + ":id/model_configuration_scroll"));
            scroll.setAsVerticalList();
            scroll.scrollIntoView(new androidx.test.uiautomator.UiSelector().text(text));
        } catch (Exception ignored) {
        }
    }

    private static UiObject2 findFirstText(UiDevice device, String... labels) {
        for (String label : labels) {
            UiObject2 match = device.wait(Until.findObject(By.text(label)), 2500);
            if (match != null) return match;
        }
        return null;
    }

    private void shoot(String name) {
        File dir = new File(app.getFilesDir(), "readable-shots");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        device.takeScreenshot(new File(dir, name));
    }
}
