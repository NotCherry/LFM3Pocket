package com.notcherry.lfm3pocket

import java.nio.file.Files
import java.nio.file.Path
import java.util.function.LongSupplier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgValidatorAliasAndFsWriteTest {
    private val nowEpochSec = 1_700_000_000L
    private val registry = ToolRegistry(LongSupplier { nowEpochSec })

    @Test
    fun reminderDefaultsBodyForIsoWhenAndKeepsEpochSecContract() {
        val isoParsed =
            registry.parseCall(
                "set_reminder",
                mapOf(
                    "when" to "2023-11-15T10:00:00Z",
                    "title" to "Call dentist",
                ),
            )
        assertTrue(isoParsed.message ?: "", isoParsed.isValid())
        val args = isoParsed.request!!.arguments
        assertEquals("", args["body"])
        assertFalse(args.containsKey("when"))

        val epochMissingBody =
            registry.parseCall(
                "set_reminder",
                mapOf(
                    "when_epoch_sec" to (nowEpochSec + 3600L),
                    "title" to "Call dentist",
                ),
            )
        assertFalse(epochMissingBody.isValid())
        assertEquals("INVALID_ARGUMENTS", epochMissingBody.status)
    }

    @Test
    fun reminderStripsIsoAliasWhenEpochSecAlsoPresent() {
        val parsed =
            registry.parseCall(
                "set_reminder",
                mapOf(
                    "when" to "2023-11-15T10:00:00Z",
                    "when_epoch_sec" to (nowEpochSec + 3600L),
                    "title" to "Pay bill",
                    "body" to "Internet",
                ),
            )
        assertTrue(parsed.message ?: "", parsed.isValid())
        val args = parsed.request!!.arguments
        assertFalse(args.containsKey("when"))
        assertEquals(nowEpochSec + 3600L, args["when_epoch_sec"])
    }

    @Test
    fun calendarToolsStripIsoAliasesWhenEpochSecAlsoPresent() {
        val listParsed =
            registry.parseCall(
                "list_events",
                mapOf(
                    "window_start" to "2023-11-15T08:00:00Z",
                    "window_start_epoch_sec" to (nowEpochSec + 600L),
                    "window_end" to "2023-11-15T12:00:00Z",
                    "window_end_epoch_sec" to (nowEpochSec + 7200L),
                ),
            )
        assertTrue(listParsed.message ?: "", listParsed.isValid())
        assertFalse(listParsed.request!!.arguments.containsKey("window_start"))
        assertFalse(listParsed.request!!.arguments.containsKey("window_end"))

        val createParsed =
            registry.parseCall(
                "create_event",
                mapOf(
                    "title" to "Standup",
                    "start" to "2023-11-15T09:00:00Z",
                    "start_epoch_sec" to (nowEpochSec + 600L),
                    "end" to "2023-11-15T09:30:00Z",
                    "end_epoch_sec" to (nowEpochSec + 2400L),
                ),
            )
        assertTrue(createParsed.message ?: "", createParsed.isValid())
        assertFalse(createParsed.request!!.arguments.containsKey("start"))
        assertFalse(createParsed.request!!.arguments.containsKey("end"))

        val updateParsed =
            registry.parseCall(
                "update_event",
                mapOf(
                    "event_id" to "42",
                    "title" to "Standup moved",
                    "start" to "2023-11-15T10:00:00Z",
                    "start_epoch_sec" to (nowEpochSec + 3600L),
                    "end" to "2023-11-15T10:30:00Z",
                    "end_epoch_sec" to (nowEpochSec + 5400L),
                ),
            )
        assertTrue(updateParsed.message ?: "", updateParsed.isValid())
        assertFalse(updateParsed.request!!.arguments.containsKey("start"))
        assertFalse(updateParsed.request!!.arguments.containsKey("end"))
    }

    @Test
    fun fsWriteIsParsedAndAllowedInApplicationHandler() {
        val parsed =
            registry.parseCall(
                "fs_write",
                mapOf(
                    "path" to "notes/hello.md",
                    "content" to "hello world",
                ),
            )
        assertTrue(parsed.message ?: "", parsed.isValid())
        assertTrue(parsed.request is ToolRegistry.FsWriteRequest)

        var dir = Path.of("").toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) dir = dir.parent
        assertNotNull(dir)
        val appSrc =
            dir!!
                .resolve("app/src/main/java/com/notcherry/lfm3pocket/Lfm3PocketApplication.kt")
                .toFile()
                .readText()
        assertTrue(
            "createToolHandler must allow ToolRegistry.FsWriteRequest",
            appSrc.contains("request !is ToolRegistry.FsWriteRequest"),
        )
    }

    @Test
    fun imagePreprocessorSkipsManualExifTransformWhenImageDecoderUsed() {
        assertFalse(ImagePreprocessor.shouldApplyExifTransform(decodedByImageDecoder = true))
        assertTrue(ImagePreprocessor.shouldApplyExifTransform(decodedByImageDecoder = false))
    }
}
