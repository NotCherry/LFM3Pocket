package com.notcherry.lfm3pocket

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.io.BufferedReader
import java.io.FileReader
import java.util.Locale

/**
 * Lightweight on-device RAM, app RSS, and thermal snapshot helper for live processing status
 * and sanitized diagnostic reports. Best-effort: never throws on restricted/test environments.
 */
object DeviceResourceMonitor {
    class Snapshot(
        totalRamMb: Long,
        availRamMb: Long,
        appRssMb: Long,
        @JvmField val lowMemory: Boolean,
        thermalState: String?,
    ) {
        @JvmField
        val totalRamMb: Long = maxOf(0L, totalRamMb)

        @JvmField
        val availRamMb: Long = maxOf(0L, availRamMb)

        @JvmField
        val appRssMb: Long = maxOf(0L, appRssMb)

        @JvmField
        val thermalState: String = thermalState ?: "unknown"

        fun compactBadge(): String {
            val sb = StringBuilder()
            if (availRamMb > 0L) {
                sb.append(String.format(Locale.US, "RAM %.1f GB free", availRamMb / 1024.0))
            }
            if (appRssMb > 0L) {
                if (sb.isNotEmpty()) sb.append(" · ")
                sb.append("app ").append(appRssMb).append(" MB")
            }
            if (lowMemory) {
                if (sb.isNotEmpty()) sb.append(" · ")
                sb.append("LOW RAM")
            }
            val showThermal = "none" != thermalState && "unknown" != thermalState && "light" != thermalState
            if (showThermal) {
                if (sb.isNotEmpty()) sb.append(" · ")
                sb.append("thermal=").append(thermalState)
            }
            return sb.toString()
        }
    }

    @JvmStatic
    fun sample(context: Context?): Snapshot {
        val mem = readMemoryInfo(context)
        val thermal = readThermalState(context)
        val rssMb = readProcVmRssMb()
        return Snapshot(mem.totalMb, mem.availMb, rssMb, mem.lowMem, thermal)
    }

    private class MemorySample(val totalMb: Long, val availMb: Long, val lowMem: Boolean)

    @Suppress("TooGenericExceptionCaught")
    private fun readMemoryInfo(context: Context?): MemorySample {
        if (context == null) return MemorySample(0L, 0L, false)
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am == null) {
                MemorySample(0L, 0L, false)
            } else {
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                MemorySample(mi.totalMem / (1024L * 1024L), mi.availMem / (1024L * 1024L), mi.lowMemory)
            }
        } catch (_: Throwable) {
            MemorySample(0L, 0L, false)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun readThermalState(context: Context?): String {
        if (context == null || Build.VERSION.SDK_INT < 29) return "unknown"
        return try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) thermalLabel(pm.currentThermalStatus) else "unknown"
        } catch (_: Throwable) {
            "unknown"
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun readProcVmRssMb(): Long =
        try {
            BufferedReader(FileReader("/proc/self/status")).useLines { lines ->
                lines.filter { it.startsWith("VmRSS:") }.firstNotNullOfOrNull { parseVmRssMb(it) } ?: 0L
            }
        } catch (_: Throwable) {
            0L
        }

    private fun parseVmRssMb(line: String): Long? {
        var kb = 0L
        var foundDigit = false
        for (i in 6 until line.length) {
            val c = line[i]
            if (c in '0'..'9') {
                kb = kb * 10L + (c - '0')
                foundDigit = true
            } else if (foundDigit) {
                break
            }
        }
        return if (foundDigit) kb / 1024L else null
    }

    private fun thermalLabel(status: Int): String =
        when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "none"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
            else -> "code_$status"
        }
}
