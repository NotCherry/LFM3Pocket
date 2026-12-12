package com.notcherry.lfm3pocket.telemetry

import com.notcherry.lfm3pocket.WorkspacePath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SecurityAnomalyDetectorTest {

    @Test
    fun parsesProcMapsHooksAndTracerPidAccurately() {
        val cleanMaps = "7f8a0000-7f8b0000 r-xp 00000000 /system/lib64/libc.so\n"
        assertTrue(SecurityAnomalyDetector.scanProcMapsForHooks(cleanMaps).isEmpty())

        val hookedMaps = """
            7f8a0000-7f8b0000 r-xp 00000000 /data/local/tmp/frida-agent-64.so
            7f9a0000-7f9b0000 r-xp 00000000 /system/framework/LSPosed.jar
        """.trimIndent()
        val hooks = SecurityAnomalyDetector.scanProcMapsForHooks(hookedMaps)
        assertTrue(hooks.contains("FRIDA"))
        assertTrue(hooks.contains("LSPOSED"))

        assertEquals(0, SecurityAnomalyDetector.parseTracerPid("Name:\thanami\nTracerPid:\t0\n"))
        assertEquals(4242, SecurityAnomalyDetector.parseTracerPid("Name:\thanami\nTracerPid:\t4242\n"))
    }

    @Test
    fun tracksAbuseSignalsAndClassifiesHighRiskFlags() {
        val detector = SecurityAnomalyDetector()
        assertFalse(detector.hasHighRiskFlags())

        assertEquals(1, detector.recordAbuseSignal("WORKSPACE_PATH", "PATH_TRAVERSAL"))
        assertEquals(2, detector.recordAbuseSignal("WORKSPACE_PATH", "PATH_TRAVERSAL"))
        assertTrue(detector.hasHighRiskFlags())
        assertTrue(detector.currentFlags().contains("ABUSE_WORKSPACE_PATH_PATH_TRAVERSAL"))

        assertTrue(SecurityAnomalyDetector.isHighRiskFlag("APK_SIGNATURE_MISMATCH"))
        assertTrue(SecurityAnomalyDetector.isHighRiskFlag("HOOK_INDICATOR_FRIDA"))
        assertFalse(SecurityAnomalyDetector.isHighRiskFlag("BUILD_DEBUGGABLE"))
    }

    @Test
    fun workspacePathTraversalStillRejectsAndRecordsSecuritySignal() {
        TelemetryHub.securityDetector.clear()
        try {
            WorkspacePath.parseSegments("../etc/passwd", false)
            fail("Expected traversal to throw")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
        assertTrue(
            "WorkspacePath traversal should record security flag",
            TelemetryHub.securityDetector.currentFlags().contains("ABUSE_WORKSPACE_PATH_PATH_TRAVERSAL"),
        )
    }
}
