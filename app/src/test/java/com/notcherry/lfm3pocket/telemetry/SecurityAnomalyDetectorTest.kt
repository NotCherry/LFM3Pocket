package com.notcherry.lfm3pocket.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.nio.charset.StandardCharsets

class SecurityAnomalyDetectorTest {

    @Test
    fun streamsMultiPageProcMapsBeyondSingle4KbRead() {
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
    fun abuseSignalEscalatesOnlyAtThresholdWithoutGlobalState() {
        val detector = SecurityAnomalyDetector()
        assertFalse(detector.hasHighRiskFlags())

        val (c1, e1) = detector.recordAbuseSignal("WORKSPACE_FS", "PARENT_TRAVERSAL", escalationThreshold = 3)
        assertEquals(1, c1)
        assertFalse(e1)
        assertFalse(detector.hasHighRiskFlags())

        val (c2, e2) = detector.recordAbuseSignal("WORKSPACE_FS", "PARENT_TRAVERSAL", escalationThreshold = 3)
        assertEquals(2, c2)
        assertFalse(e2)
        assertFalse(detector.hasHighRiskFlags())

        val (c3, e3) = detector.recordAbuseSignal("WORKSPACE_FS", "PARENT_TRAVERSAL", escalationThreshold = 3)
        assertEquals(3, c3)
        assertTrue(e3)
        assertTrue(detector.hasHighRiskFlags())
        assertTrue(detector.currentFlags().contains("ABUSE_WORKSPACE_FS_PARENT_TRAVERSAL"))
    }
}
