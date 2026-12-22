package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.XmlResourceParser;
import android.os.Build;
import android.provider.Settings;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.xmlpull.v1.XmlPullParser;

import java.util.List;

/**
 * Deterministic gate for the default-assistant defect: Dawid reported
 * "Set as default assistant not working at all".
 *
 * Root cause: ROLE_ASSISTANT is requestable="false" in PermissionController,
 * so the old button's createRequestRoleIntent finished instantly with no UI.
 * This gate proves (1) the package actually qualifies for the role
 * (VoiceInteractionService + supportsAssist + session/recognition services +
 * ACTION_ASSIST activity), and (2) tapping the real Settings button fires the
 * system Assist picker intent, never a role-request intent.
 */
@RunWith(AndroidJUnit4.class)
public final class DefaultAssistantRoleE2eTest {
    private static final long WAIT = 12000;
    private static final String VIS_ACTION =
            "android.service.voice.VoiceInteractionService";
    private static final String REQUEST_ROLE_ACTION =
            "android.app.role.action.REQUEST_ROLE";

    @Test
    public void packageQualifiesForAssistantRole() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        PackageManager pm = context.getPackageManager();
        String pkg = context.getPackageName();

        List<ResolveInfo> services = pm.queryIntentServices(
                new Intent(VIS_ACTION).setPackage(pkg),
                PackageManager.GET_META_DATA);
        assertEquals("exactly one VoiceInteractionService must be declared",
                1, services.size());
        ServiceInfo service = services.get(0).serviceInfo;
        assertEquals("com.notcherry.lfm3pocket.HanamiVoiceInteractionService",
                service.name);
        assertEquals("VIS must require BIND_VOICE_INTERACTION or the framework "
                        + "rejects it with a parse error",
                "android.permission.BIND_VOICE_INTERACTION", service.permission);
        assertTrue("VIS must be exported for the system to bind",
                service.exported);
        assertNotNull("VIS meta-data missing", service.metaData);
        int xmlRes = service.metaData.getInt("android.voice_interaction");
        assertTrue("android.voice_interaction meta-data must point at xml",
                xmlRes != 0);

        String sessionService = null;
        String recognitionService = null;
        boolean supportsAssist = false;
        try (XmlResourceParser parser = context.getResources().getXml(xmlRes)) {
            int event;
            while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
                if (event != XmlPullParser.START_TAG) continue;
                assertEquals("voice-interaction-service", parser.getName());
                for (int i = 0; i < parser.getAttributeCount(); i++) {
                    String name = parser.getAttributeName(i);
                    String value = parser.getAttributeValue(i);
                    if ("sessionService".equals(name)) sessionService = value;
                    if ("recognitionService".equals(name)) recognitionService = value;
                    if ("supportsAssist".equals(name)) {
                        supportsAssist = "true".equals(value);
                    }
                }
            }
        }
        assertTrue("supportsAssist must be true for ROLE_ASSISTANT",
                supportsAssist);
        assertEquals("com.notcherry.lfm3pocket.HanamiVoiceInteractionSessionService",
                sessionService);
        assertEquals("com.notcherry.lfm3pocket.HanamiRecognitionService",
                recognitionService);
        // Both named services must really be declared components.
        pm.getServiceInfo(new ComponentName(pkg, sessionService), 0);
        pm.getServiceInfo(new ComponentName(pkg, recognitionService), 0);

        ResolveInfo assist = pm.resolveActivity(
                new Intent(Intent.ACTION_ASSIST)
                        .addCategory(Intent.CATEGORY_DEFAULT)
                        .setPackage(pkg),
                0);
        assertNotNull("ACTION_ASSIST activity must resolve", assist);
        assertEquals("com.notcherry.lfm3pocket.AssistEntryActivity",
                assist.activityInfo.name);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager roles = context.getSystemService(RoleManager.class);
            assertNotNull(roles);
            assertTrue("ROLE_ASSISTANT must be available on this device",
                    roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT));
        }
    }

    @Test
    public void settingsButtonOpensSystemAssistPickerNotRoleRequest() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Instrumentation instrumentation =
                InstrumentationRegistry.getInstrumentation();
        UiDevice device = UiDevice.getInstance(instrumentation);
        String pkg = context.getPackageName();

        // Block both candidate intents so no system UI actually opens; the
        // gate asserts which one the real button fires.
        Instrumentation.ActivityMonitor pickerMonitor = instrumentation.addMonitor(
                new IntentFilter(Settings.ACTION_VOICE_INPUT_SETTINGS), null, true);
        Instrumentation.ActivityMonitor defaultAppsMonitor = instrumentation.addMonitor(
                new IntentFilter(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                null, true);
        Instrumentation.ActivityMonitor roleRequestMonitor = instrumentation.addMonitor(
                new IntentFilter(REQUEST_ROLE_ACTION), null, true);
        try (ActivityScenario<MainActivity> scenario =
                     ActivityScenario.launch(MainActivity.class)) {
            assertNotNull(device.wait(
                    Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)),
                    WAIT));
            SettingsScrollHelper.openSettings(device, pkg, WAIT);
            SettingsScrollHelper.scrollToViewId(
                    scenario, device, R.id.settings_default_assistant);
            UiObject2 button = device.wait(
                    Until.findObject(By.res(pkg, "settings_default_assistant")
                            .enabled(true)),
                    WAIT);
            assertNotNull("default-assistant button missing", button);
            assertNotNull("held-state status label missing",
                    device.wait(
                            Until.findObject(
                                    By.res(pkg, "settings_default_assistant_status")),
                            WAIT));
            button.click();

            long deadline = System.currentTimeMillis() + WAIT;
            while (System.currentTimeMillis() < deadline
                    && pickerMonitor.getHits() == 0
                    && defaultAppsMonitor.getHits() == 0
                    && roleRequestMonitor.getHits() == 0) {
                device.waitForIdle(200);
            }
            if (roleRequestMonitor.getHits() > 0) {
                fail("button fired a role-request intent; ROLE_ASSISTANT is "
                        + "not requestable, so that is a silent no-op");
            }
            assertTrue("button must open the system Assist/default-apps picker",
                    pickerMonitor.getHits() + defaultAppsMonitor.getHits() > 0);
        } finally {
            instrumentation.removeMonitor(pickerMonitor);
            instrumentation.removeMonitor(defaultAppsMonitor);
            instrumentation.removeMonitor(roleRequestMonitor);
        }
    }
}
