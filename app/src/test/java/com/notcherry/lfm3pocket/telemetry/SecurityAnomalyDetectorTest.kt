package com.notcherry.lfm3pocket.telemetry

import com.notcherry.lfm3pocket.WorkspacePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream
import java.nio.charset.StandardCharsets

class SecurityAnomalyDetectorTest {

    @Test
    fun streamsMultiPageProcMapsBeyondSingle4KbRead() {
        // Simulate procfs seq_file returning small ~256-byte chunks with hook marker at ~24 KB offset.
        val padding = "7f8a0000-7f8b0000 r-xp 00000000 /system/lib64/libc.so\n".repeat(450)
        val payload = (padding + "7f9a0000-7f9b0000 r-xp 00000000 /data/local/tmp/frida-agent-64.so\n")
            .toByteArray(StandardCharsets.UTF_8)
        val chunkedStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int = if (pos < payload.size) payload[pos++].toInt() and 0xff else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= payload.size) return -1
                val take = minOf(len, 256, payload.size - pos)
                System.arraycopy(payload, pos, b, off, take)
                pos += take
                return take
            }
        }
        val hooks = SecurityAnomalyDetector.scanProcMapsStream(chunkedStream)
        assertTrue("Must detect Frida marker past initial 4KB procfs page", hooks.contains("FRIDA"))
        assertEquals(4242, SecurityAnomalyDetector.parseTracerPid("Name:\thanami\nTracerPid:\t4242\n"))
    }

    @Test
    fun workspacePathDoesNotFalseAlertOnLlmAbsOrDotMistakesAndThresholdsParentTraversal() {
        LocalTelemetryHub.securityDetector.clear()

        // Normal LLM mistakes: /Notes/x.md and ./notes.md should throw, NOT raise high-risk security flags.
        try {
            WorkspacePath.normalize("/Notes/x.md", false)
            fail("Expected absolute path rejection")
        } catch (_: IllegalArgumentException) {}
        try {
            WorkspacePath.normalize("./notes.md", false)
            fail("Expected dot segment rejection")
        } catch (_: IllegalArgumentException) {}
        assertFalse("Benign LLM path mistakes must not trigger high-risk flags",
            LocalTelemetryHub.securityDetector.hasHighRiskFlags())

        // Parent traversal escalates only at threshold >= 3.
        repeat(2) {
            try {
                WorkspacePath.parseSegments("../etc/passwd", false)
                fail("Expected traversal rejection")
            } catch (_: IllegalArgumentException) {}
        }
        assertFalse("Below threshold (2 < 3) should not yet escalate",
            LocalTelemetryHub.securityDetector.hasHighRiskFlags())

        try {
            WorkspacePath.parseSegments("../etc/passwd", false)
            fail("Expected traversal rejection")
        } catch (_: IllegalArgumentException) {}
        assertTrue("At threshold (3) should record ABUSE_WORKSPACE_PATH_PARENT_TRAVERSAL",
            LocalTelemetryHub.securityDetector.currentFlags().contains("ABUSE_WORKSPACE_PATH_PARENT_TRAVERSAL"))
    }
}
