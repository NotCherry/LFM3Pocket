package com.notcherry.lfm3pocket

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Regression contract for #534: on cold start the model preload finished in
 * ~11 s, but the Home strip stayed on "loading" for 5-8 minutes. Home only
 * refreshed its model state on composition and ON_RESUME, and the preload
 * completion notified only the single attached Ui viewer — which does not
 * exist while Home is showing (MainActivity is not created yet). The
 * runtime must notify model-state listeners when loading starts/finishes,
 * and Home must subscribe for as long as it is composed.
 */
class HomeModelStatusRefreshContractTest {
    @Test
    fun loadCompletionNotifiesListenersAfterLoadingClears() {
        val runtime = readMain("ModelRuntime.java")
        val completion = segment(
            runtime,
            "String status = failure == null",
            "return loaded != 0L;",
        )
        val cleared = completion.indexOf("loading = false;")
        val notified = completion.indexOf("notifyModelStateListeners();")
        assertTrue("load completion must clear loading", cleared >= 0)
        assertTrue(
            "load completion must notify model-state listeners after clearing loading",
            notified > cleared,
        )
    }

    @Test
    fun preloadStartAndFailureNotifyListeners() {
        val runtime = readMain("ModelRuntime.java")
        val preload = segment(
            runtime,
            "public void preloadSavedModel()",
            "public void loadSavedModelAsync(",
        )
        val notifications = preload.split("notifyModelStateListeners();").size - 1
        assertTrue(
            "preload must notify on loading start and on failure, found $notifications",
            notifications >= 2,
        )
    }

    @Test
    fun homeSubscribesWhileComposedAndUnsubscribesOnDispose() {
        val home = readMain("ComposeHostScreens.kt")
        val effect = segment(home, "DisposableEffect(lifecycleOwner, context)", "val hasModel")
        val subscribed = effect.indexOf("runtime?.addModelStateListener(modelStateListener)")
        val dispose = effect.indexOf("onDispose {")
        val unsubscribed = effect.indexOf("runtime?.removeModelStateListener(modelStateListener)")
        assertTrue("Home must subscribe to model-state changes", subscribed >= 0)
        assertTrue("Home must unsubscribe in onDispose", unsubscribed > dispose && dispose > subscribed)
        assertTrue(
            "the listener must repaint Home model state",
            effect.contains("val modelStateListener = Runnable { refreshModel() }"),
        )
    }

    private fun segment(source: String, startMarker: String, endMarker: String): String {
        val start = source.indexOf(startMarker)
        assertTrue("$startMarker missing", start >= 0)
        val end = source.indexOf(endMarker, start)
        assertTrue("$endMarker missing after $startMarker", end > start)
        return source.substring(start, end)
    }

    private fun readMain(fileName: String): String =
        repoRoot()
            .resolve("app/src/main/java/com/notcherry/lfm3pocket/$fileName")
            .toFile()
            .readText()

    private fun repoRoot(): Path {
        var dir = Path.of("").toAbsolutePath()
        while (!Files.exists(dir.resolve("settings.gradle"))) {
            dir = dir.parent
        }
        return dir
    }
}
