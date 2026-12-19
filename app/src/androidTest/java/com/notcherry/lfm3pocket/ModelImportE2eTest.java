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
public final class ModelImportE2eTest {
    private static final long WAIT = 12000;
    @Test public void safPickerImportsModelAndRejectsCorruptReplacement() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        TestLfm3PocketApplication app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        context.getSharedPreferences("MainActivity", 0).edit().clear().commit();
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        String pkg = context.getPackageName();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            choose(scenario, device, pkg, "valid.gguf");
            backToChat(device, pkg);
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)), WAIT));
            String selected = context.getSharedPreferences("MainActivity", 0).getString("model", "");
            assertEquals(1024 * 1024, new File(selected).length());
            choose(scenario, device, pkg, "damaged.gguf");
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_status").textContains("Import failed")), WAIT));
            assertEquals(selected, context.getSharedPreferences("MainActivity", 0).getString("model", ""));
            assertTrue(new File(selected).isFile());
            File[] partials = new File(context.getFilesDir(), "models").listFiles((d,n) -> n.endsWith(".partial"));
            assertNotNull(partials); assertEquals(0, partials.length);
            backToChat(device, pkg);
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)), WAIT));
        }
    }
    @Test public void metadataRejectsWrongRoleAndMismatchedPairBeforeAcceptingProperPair() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        TestLfm3PocketApplication app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        context.getSharedPreferences("MainActivity",0).edit().clear().commit();
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        String pkg = context.getPackageName();
        try(ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            choose(scenario,device,pkg,"projector.gguf");
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_status").textContains("Model error")),WAIT));
            assertEquals("",context.getSharedPreferences("MainActivity",0).getString("model",""));
            choose(scenario,device,pkg,"valid.gguf");
            backToChat(device, pkg);
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_attach_toggle").enabled(true)),WAIT));
            choose(scenario,device,pkg,"wrong-family.gguf","import_projector",R.id.import_projector);
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_status").textContains("Cannot verify matching")),WAIT));
            assertEquals("",context.getSharedPreferences("MainActivity",0).getString("mmproj",""));
            choose(scenario,device,pkg,"projector.gguf","import_projector",R.id.import_projector);
            assertNotNull(device.wait(Until.findObject(By.res(pkg,"chat_status").textContains("Model and projector loaded")),WAIT));
            assertFalse(context.getSharedPreferences("MainActivity",0).getString("mmproj","").isEmpty());
        }
    }
    @Test public void openExternalStorageModelAndProjectorSucceedsWhenFdPathReopenIsDenied() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        TestLfm3PocketApplication app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        app.externalModels().releaseAll();
        context.getSharedPreferences("MainActivity", 0).edit().clear().commit();
        context.getSharedPreferences("external_models", 0).edit().clear().commit();
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        String pkg = context.getPackageName();
        File restrictedModel = new File(context.getCacheDir(), "restricted-valid.gguf");
        File restrictedProj = new File(context.getCacheDir(), "restricted-projector.gguf");
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            choose(scenario, device, pkg, "restricted-valid.gguf", "open_model_uri", R.id.open_model_uri);
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_status").textContains("Text model ready")), WAIT));
            SettingsScrollHelper.scrollToViewId(scenario, device, R.id.open_model_uri);
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "open_model_uri").enabled(true)), WAIT));
            assertTrue("Expected FD >= 0 for SAF model", app.scriptedEngine().loadedModelFd() >= 0);
            assertFalse("Expected /proc/self/fd path reopen to be denied on restricted SAF fixture",
                    ExternalModelStore.canReopenPathReadOnly(app.scriptedEngine().loadedPath()));

            ModelLibraryStore.Snapshot snap = new ModelLibraryStore(
                    context.getSharedPreferences("MainActivity", 0)).snapshot();
            assertEquals(1, snap.models.size());
            ModelLibraryStore.SavedModel savedModel = snap.models.get(0);
            assertEquals(ModelLibraryStore.Source.EXTERNAL_URI, savedModel.source);
            assertEquals("omni2b", savedModel.familyId);
            assertEquals(1024L * 1024L, savedModel.sizeBytes);

            choose(scenario, device, pkg, "restricted-projector.gguf", "open_projector_uri", R.id.open_projector_uri);
            // Projector staging + reload is the slowest import path on CI.
            UiObject2 projectorStatus = device.wait(Until.findObject(By.res(pkg, "chat_status").textContains("Model and projector loaded")), 30000);
            if (projectorStatus == null) {
                UiObject2 status = device.findObject(By.res(pkg, "chat_status"));
                org.junit.Assert.fail("Projector status missing, actual=["
                        + (status == null ? null : status.getText()) + "]"
                        + " loadedProjector=" + app.scriptedEngine().loadedProjectorPath());
            }
            SettingsScrollHelper.scrollToViewId(scenario, device, R.id.open_projector_uri);
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "open_projector_uri").enabled(true)), WAIT));
            String projPath = app.scriptedEngine().loadedProjectorPath();
            assertNotNull(projPath);
            assertFalse("Projector path must fall back to staged cache when /proc/self/fd reopen is denied",
                    projPath.startsWith("/proc/self/fd/"));
            assertTrue("Projector must stage inside mmproj-stage", projPath.contains("mmproj-stage"));
            assertFalse("CPU mode must clean up staged projector immediately after load",
                    new File(projPath).exists());

            backToChat(device, pkg);
            assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_attach_toggle").enabled(true)), WAIT));
        } finally {
            app.externalModels().releaseAll();
            context.getSharedPreferences("external_models", 0).edit().clear().commit();
            context.getSharedPreferences("MainActivity", 0).edit().clear().commit();
            for (File f : new File[] { restrictedModel, restrictedProj }) {
                if (f.exists()) {
                    try { android.system.Os.chmod(f.getAbsolutePath(), 0600); }
                    catch (android.system.ErrnoException ignored) { }
                    f.delete();
                }
            }
        }
    }
    private void openSettings(UiDevice device, String pkg) {
        SettingsScrollHelper.openSettings(device, pkg, WAIT);
    }
    private void backToChat(UiDevice device, String pkg) {
        UiObject2 back = device.wait(Until.findObject(By.res(pkg, "nav_chat").enabled(true)), 2000);
        if (back != null) back.click();
        assertNotNull(device.wait(Until.findObject(By.res(pkg, "chat_send")), WAIT));
    }
    private void choose(ActivityScenario<MainActivity> scenario, UiDevice device, String pkg, String name) throws Exception {
        choose(scenario, device, pkg, name, "import_model", R.id.import_model);
    }
    private void choose(ActivityScenario<MainActivity> scenario, UiDevice device, String pkg, String name, String control, int controlId) throws Exception {
        openSettings(device, pkg);
        SettingsScrollHelper.scrollToViewId(scenario, device, controlId);
        UiObject2 button = device.wait(Until.findObject(By.res(pkg, control).enabled(true)), WAIT);
        assertNotNull(button); button.click();
        ImageAttachmentE2eTest.selectFixtureDocument(device, name);
    }
}
