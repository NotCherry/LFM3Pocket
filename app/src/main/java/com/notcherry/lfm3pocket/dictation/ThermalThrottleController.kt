package com.notcherry.lfm3pocket.dictation

import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * Translates Android PowerManager thermal status (API 29+, safely no-op on API 26–28)
 * into deterministic execution budgets so 15–60 minute recordings never lose audio
 * under sustained thermal pressure.
 */
object ThermalThrottlePolicy {
    // Mirrors PowerManager.THERMAL_STATUS_* constants for JVM unit testability.
    const val STATUS_NONE = 0
    const val STATUS_LIGHT = 1
    const val STATUS_MODERATE = 2
    const val STATUS_SEVERE = 3
    const val STATUS_CRITICAL = 4
    const val STATUS_EMERGENCY = 5
    const val STATUS_SHUTDOWN = 6

    fun resolve(thermalStatus: Int): ThermalExecutionMode = when {
        thermalStatus >= STATUS_SEVERE -> ThermalExecutionMode.RECORD_ONLY
        thermalStatus == STATUS_MODERATE -> ThermalExecutionMode.THROTTLED
        else -> ThermalExecutionMode.NORMAL
    }
}

class ThermalThrottleController(
    context: Context,
    private val onModeChanged: (ThermalExecutionMode) -> Unit,
) : AutoCloseable {
    private val powerManager: PowerManager? =
        context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var api29Listener: PowerManager.OnThermalStatusChangedListener? = null
    @Volatile
    var currentMode: ThermalExecutionMode = ThermalExecutionMode.NORMAL
        private set

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (api29Listener != null) return
        val pm = powerManager ?: return
        val initial = ThermalThrottlePolicy.resolve(pm.currentThermalStatus)
        currentMode = initial
        onModeChanged(initial)
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            val next = ThermalThrottlePolicy.resolve(status)
            if (next != currentMode) {
                currentMode = next
                onModeChanged(next)
            }
        }
        api29Listener = listener
        pm.addThermalStatusListener(listener)
    }

    override fun close() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = powerManager ?: return
        val listener = api29Listener ?: return
        api29Listener = null
        try {
            pm.removeThermalStatusListener(listener)
        } catch (_: Throwable) {
            // Ignore teardown race on OEM power managers.
        }
    }
}
