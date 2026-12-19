package com.notcherry.lfm3pocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.UiScrollable;
import androidx.test.uiautomator.UiSelector;
import androidx.test.uiautomator.Until;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

/** Real SAF-to-chat UI journey for image preview, replacement, removal and invalid data. */
@RunWith(AndroidJUnit4.class)
public final class ImageAttachmentE2eTest {
    private static final long WAIT = 15000L;

    @Test public void attachReplaceRemoveAndRejectInvalidImageWithoutStalePath() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        TestLfm3PocketApplication app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        File model = new File(context.getFilesDir(), "image-attachment-e2e.gguf");
        TestGgufFixtures.model(model);
        assertTrue(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).edit().clear()
                .putString("model", model.getAbsolutePath()).putBoolean("search_enabled", false).commit());

        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        String packageName = context.getPackageName();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotNull("Chat should be ready before opening the image picker", device.wait(
                    Until.findObject(By.res(packageName, "chat_attach_toggle").enabled(true)), WAIT));

            chooseImage(device, packageName, "valid-photo.jpg");
            UiObject2 preview = device.wait(Until.findObject(By.res(packageName, "image_preview")), WAIT);
            assertNotNull("Selected image should render an attachment preview", preview);
            final String[] originalPath = new String[1];
            scenario.onActivity(activity -> originalPath[0] = activity.pendingMediaPathForTest());
            assertNotNull(originalPath[0]);
            assertTrue(new File(originalPath[0]).isFile());

            chooseImage(device, packageName, "replacement-photo.jpg");
            assertNotNull("Replacement image should render its preview", device.wait(
                    Until.findObject(By.res(packageName, "image_preview")), WAIT));
            final String[] replacementPath = new String[1];
            scenario.onActivity(activity -> replacementPath[0] = activity.pendingMediaPathForTest());
            assertNotNull(replacementPath[0]);
            assertNotEquals("Replacement must point to a new private file", originalPath[0], replacementPath[0]);
            assertFalse("Replacing an image must delete the previous temporary file", new File(originalPath[0]).exists());

            UiObject2 remove = device.wait(Until.findObject(By.res(packageName, "image_remove")), WAIT);
            assertNotNull(remove);
            remove.click();
            assertNotNull(device.wait(Until.findObject(By.res(packageName, "chat_status")
                    .textContains("Photo removed")), WAIT));
            assertEquals("Removal must clear the path consumed by the inference session", "",
                    currentPendingPath(scenario));
            assertFalse("Removing must clean the replacement image file", new File(replacementPath[0]).exists());
            assertEquals(null, device.wait(Until.findObject(By.res(packageName, "image_attachment")), 1000));

            chooseImage(device, packageName, "invalid-photo.jpg");
            assertNotNull("Unreadable image data must be rejected in chat", device.wait(
                    Until.findObject(By.res(packageName, "chat_status")
                            .textContains("Photo import failed: Selected file is not a readable image")), WAIT));
            assertEquals("Invalid selection must not leave a stale path", "", currentPendingPath(scenario));
            assertEquals(null, device.wait(Until.findObject(By.res(packageName, "image_attachment")), 1000));

            chooseImage(device, packageName, "truncated-photo.png");
            assertNotNull("An image with a valid header but missing pixels must be rejected", device.wait(
                    Until.findObject(By.res(packageName, "chat_status")
                            .textContains("Photo import failed: Selected file is not a readable image")), WAIT));
            assertEquals("Undecodable image data must not leave a stale path", "", currentPendingPath(scenario));
            assertEquals(null, device.wait(Until.findObject(By.res(packageName, "image_attachment")), 1000));

            chooseImage(device, packageName, "large-dimensions-photo.jpg");
            UiObject2 highResolutionStatus = device.wait(Until.findObject(By.res(packageName, "chat_status")
                    .textContains("Photo import failed: Image dimensions exceed")), WAIT);
            assertNotNull("Oversized images must be rejected before native decode", highResolutionStatus);
            String highResolutionReason = highResolutionStatus.getText();
            assertTrue("Unexpected high-resolution rejection: " + highResolutionReason,
                    highResolutionReason.contains("40 megapixel") || highResolutionReason.contains("8192 pixel"));
            assertEquals("Rejected high-resolution image must not leave a stale path", "", currentPendingPath(scenario));
            assertEquals(null, device.wait(Until.findObject(By.res(packageName, "image_attachment")), 1000));

            chooseImage(device, packageName, "oversized-photo.jpg");
            assertNotNull("Oversized files must be stopped while copying from SAF", device.wait(
                    Until.findObject(By.res(packageName, "chat_status")
                            .textContains("Photo import failed: Selected image exceeds the 32 MiB limit")), WAIT));
            assertEquals("Rejected oversized image must not leave a stale path", "", currentPendingPath(scenario));
            assertEquals(null, device.wait(Until.findObject(By.res(packageName, "image_attachment")), 1000));
        }
    }

    @Test public void attachRealWorldPdfAndTextDocumentWithoutHangingAndSubmitPrompt() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        TestLfm3PocketApplication app = (TestLfm3PocketApplication) context.getApplicationContext();
        app.scriptedEngine().resetForTest();
        File model = new File(context.getFilesDir(), "doc-attachment-e2e.gguf");
        TestGgufFixtures.model(model);
        assertTrue(context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).edit().clear()
                .putString("model", model.getAbsolutePath()).putBoolean("search_enabled", false).commit());

        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        String packageName = context.getPackageName();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertNotNull("Chat should be ready before opening the document picker", device.wait(
                    Until.findObject(By.res(packageName, "chat_attach_toggle").enabled(true)), WAIT));

            chooseDocument(device, packageName, "sample-graphics.pdf");
            confirmPdfTextOnlyMode(device, context);
            assertNotNull("PDF attachment chip must render without endless loading", device.wait(
                    Until.findObject(By.res(packageName, "document_attachment_0")), WAIT));
            assertNotNull("Send must re-enable after PDF attachment completes", device.wait(
                    Until.findObject(By.res(packageName, "chat_send").enabled(true)), WAIT));

            chooseDocument(device, packageName, "sample-notes.txt");
            assertNotNull("Second document attachment chip must render", device.wait(
                    Until.findObject(By.res(packageName, "document_attachment_1")), WAIT));
            assertNotNull("Send must re-enable after second document attachment", device.wait(
                    Until.findObject(By.res(packageName, "chat_send").enabled(true)), WAIT));

            // Citation gate: document answers must quote a verified fragment,
            // so the scripted reply cites the fixture PDF verbatim.
            app.scriptedEngine().setAssistantTokenOverride(
                    "FAKE_STREAM_BEGIN\n[cite: sample-graphics.pdf] \"Hanami PDF fixture: codeword SUNRISE-42\"");
            app.scriptedEngine().completeFirstTurn();
            scenario.onActivity(activity -> activity.sendForTest("What are the codewords?"));
            assertNotNull("Assistant response must stream after PDF + text attachment", device.wait(
                    Until.findObject(By.res(packageName, "chat_transcript").textContains("FAKE_STREAM_BEGIN")), WAIT));
            String prompt = app.scriptedEngine().lastPrompt();
            assertNotNull(prompt);
            assertTrue("Prompt must include extracted PDF text: " + prompt, prompt.contains("SUNRISE-42"));
            assertTrue("Prompt must include attached text file: " + prompt, prompt.contains("SOLAR-77"));
            assertNotNull("Chat controls must recover after response completes", device.wait(
                    Until.findObject(By.res(packageName, "chat_attach_toggle").enabled(true)), WAIT));
        }
    }

    static void confirmPdfTextOnlyMode(UiDevice device, Context context) {
        String textOnlyLabel = context.getString(R.string.pdf_mode_text_only);
        String asImagesLabel = context.getString(R.string.pdf_mode_as_images);
        UiObject2 textOnly = device.wait(Until.findObject(By.text(textOnlyLabel)), WAIT);
        assertNotNull("PDF mode selector dialog should offer Text only option", textOnly);
        assertNotNull("PDF mode selector dialog should offer As images option",
                device.findObject(By.text(asImagesLabel)));
        textOnly.click();
        device.waitForIdle();
    }

    private static String currentPendingPath(ActivityScenario<MainActivity> scenario) {
        final String[] path = new String[1];
        scenario.onActivity(activity -> path[0] = activity.pendingMediaPathForTest());
        return path[0];
    }

    private static void chooseDocument(UiDevice device, String packageName, String name) throws Exception {
        SettingsScrollHelper.openAttachTray(device, packageName, WAIT);
        UiObject2 docButton = device.wait(Until.findObject(By.res(packageName, "chat_document").enabled(true)), WAIT);
        assertNotNull("Document picker button should be available", docButton);
        docButton.click();
        selectFixtureDocument(device, name);
    }

    private static void chooseImage(UiDevice device, String packageName, String name) throws Exception {
        SettingsScrollHelper.openAttachTray(device, packageName, WAIT);
        UiObject2 photoButton = device.wait(Until.findObject(By.res(packageName, "chat_photo").enabled(true)), WAIT);
        assertNotNull("Photo picker button should be available", photoButton);
        photoButton.click();
        selectFixtureDocument(device, name);
    }

    static void selectFixtureDocument(UiDevice device, String name) throws Exception {
        java.util.regex.Pattern documentDescription = java.util.regex.Pattern.compile(
                "^" + java.util.regex.Pattern.quote(name) + ",.*");
        UiObject2 file = findDocumentItem(device, name, documentDescription, 1500);
        if (file == null) {
            UiObject2 roots = device.wait(Until.findObject(By.descContains("Show roots")), WAIT);
            assertNotNull("SAF storage drawer", roots);
            roots.click();
            UiObject root = device.findObject(new UiSelector().resourceIdMatches(".*:id/roots_list")
                    .childSelector(new UiSelector().text("LFM test files")));
            assertTrue("SAF fixture root", root.waitForExists(WAIT));
            root.click();
            java.util.regex.Pattern dirListPattern = java.util.regex.Pattern.compile(".*:id/dir_list");
            device.wait(Until.hasObject(By.res(dirListPattern)), WAIT);
            file = findDocumentItem(device, name, documentDescription, 1500);
            if (file == null) {
                UiScrollable list = new UiScrollable(new UiSelector().resourceIdMatches(".*:id/dir_list"));
                try {
                    list.scrollIntoView(new UiSelector().text(name));
                } catch (Exception ignored) {
                    try {
                        list.scrollIntoView(new UiSelector().descriptionMatches(documentDescription.pattern()));
                    } catch (Exception ignoredAgain) {
                    }
                }
                file = findDocumentItem(device, name, documentDescription, 1500);
            }
            // DocumentsUI grid inside CollapsingToolbarLayout can stop early in UiScrollable;
            // fall back to bounded swipes across dir_list until the fixture scrolls into view.
            for (int swipe = 0; file == null && swipe < 8; swipe++) {
                UiObject2 dirList = device.findObject(By.res(dirListPattern));
                if (dirList == null) break;
                android.graphics.Rect listBounds = dirList.getVisibleBounds();
                if (listBounds.height() <= 0) break;
                int x = listBounds.centerX();
                int startY = listBounds.top + (listBounds.height() * 4 / 5);
                int endY = listBounds.top + (listBounds.height() / 5);
                device.swipe(x, startY, x, endY, 18);
                device.waitForIdle();
                file = findDocumentItem(device, name, documentDescription, 1000);
            }
        }
        if (file == null) {
            java.io.ByteArrayOutputStream hierarchy = new java.io.ByteArrayOutputStream();
            device.dumpWindowHierarchy(hierarchy);
            org.junit.Assert.fail("SAF document should be listed: " + name + ". "
                    + hierarchy.toString("UTF-8"));
        }
        android.graphics.Rect bounds = file.getVisibleBounds();
        if (name.equals(file.getText())) {
            // Filename TextView directly: tap center so multi-select/single-select picks the file (not preview).
            device.click(bounds.centerX(), bounds.centerY());
        } else {
            // Card container in grid mode: click the bottom nameplate label to avoid platform quick-view.
            device.click(bounds.centerX(), bounds.top + (bounds.height() * 9 / 10));
        }
        device.waitForIdle();
    }

    private static UiObject2 findDocumentItem(UiDevice device, String name,
                                              java.util.regex.Pattern documentDescription, long timeoutMs) {
        UiObject2 byDesc = device.wait(Until.findObject(By.desc(documentDescription)), timeoutMs);
        if (byDesc != null) return byDesc;
        UiObject2 byTitle = device.wait(Until.findObject(By.res("android:id/title").text(name)), Math.min(timeoutMs, 1200L));
        if (byTitle != null) return byTitle;
        return device.wait(Until.findObject(By.text(name)), Math.min(timeoutMs, 800L));
    }
}
