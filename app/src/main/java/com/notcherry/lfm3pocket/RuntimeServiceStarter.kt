package com.notcherry.lfm3pocket

import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Starts [ModelRuntimeService] without arming the foreground-service
 * deadline on the common path.
 *
 * `startForegroundService` gives the main thread a few seconds to
 * reach `startForeground`. The first frame often still owns that thread,
 * so the deadline fires first. `startService` does not arm it; the
 * service still promotes itself in `onCreate`. If the app is already in
 * the background and plain start is refused, fall back to the foreground API.
 */
object RuntimeServiceStarter {
    fun interface Starter {
        fun start()
    }

    /**
     * @param plainStartRefused true when `startService` already threw
     *   [IllegalStateException] because the app is background-restricted
     */
    @JvmStatic
    fun preferPlainStart(plainStartRefused: Boolean): Boolean = !plainStartRefused

    @JvmStatic
    fun start(app: Context, intent: Intent): Boolean =
        start(
            Starter { app.startService(intent) },
            Starter {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                }
            },
            Build.VERSION.SDK_INT,
        )

    @JvmStatic
    fun start(plainStarter: Starter, foregroundStarter: Starter, sdkInt: Int): Boolean =
        try {
            plainStarter.start()
            true
        } catch (_: IllegalStateException) {
            startForegroundFallback(foregroundStarter, sdkInt)
        } catch (_: SecurityException) {
            startForegroundFallback(foregroundStarter, sdkInt)
        }

    private fun startForegroundFallback(foregroundStarter: Starter, sdkInt: Int): Boolean {
        // preferPlainStart(true) is false: plain start was refused.
        if (preferPlainStart(true) || sdkInt < Build.VERSION_CODES.O) return false
        return try {
            foregroundStarter.start()
            true
        } catch (_: IllegalStateException) {
            // Android 12+ throws ForegroundServiceStartNotAllowedException (subclass of
            // IllegalStateException) when background-restricted; refuse cleanly instead of crashing.
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
