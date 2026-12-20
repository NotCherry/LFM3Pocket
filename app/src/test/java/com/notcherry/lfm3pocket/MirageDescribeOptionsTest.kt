package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MirageDescribeOptionsTest {
    @Test
    fun defaultsRequestLedgerSectionsWithoutMasksOrReasoning() {
        val json = MirageDescribeOptions().toJsonString()
        assertTrue(json.contains("\"scene\""))
        assertTrue(json.contains("\"objects\""))
        assertTrue(json.contains("\"text\""))
        assertFalse(json.contains("reasoning"))
        assertFalse(json.contains("mask"))
    }

    @Test
    fun builderEmitsAllOptionKeys() {
        val options = buildMirageDescribeOptions {
            sections(listOf("scene", "objects", "text"))
            fields(listOf("bbox", "score"))
            conf(0.4)
            textConf(0.6)
            maxObjects(12)
            maxTextLines(8)
            maskFormat("polygons")
        }
        val json = options.toJsonString()
        assertTrue(json.contains("\"conf\":0.4"))
        assertTrue(json.contains("\"text_conf\":0.6"))
        assertTrue(json.contains("\"max_objects\":12"))
        assertTrue(json.contains("\"max_text_lines\":8"))
        assertTrue(json.contains("\"mask_format\":\"polygons\""))
        assertEquals(12, options.maxObjects)
    }

    @Test
    fun rejectsReasoningUnknownAndOutOfRangeOptions() {
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(sections = listOf("scene", "reasoning"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(sections = listOf("bogus"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(fields = listOf("bogus"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(conf = 1.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(textConf = -0.1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(maxObjects = 65)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(maxTextLines = 33)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MirageDescribeOptions(maskFormat = "none")
        }
    }
}
