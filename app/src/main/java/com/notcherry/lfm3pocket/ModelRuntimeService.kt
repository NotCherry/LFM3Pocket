package com.notcherry.lfm3pocket

import android.app.Notification
import android.app.NotificationManager
import android.app.RemoteInput
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import java.util.function.IntConsumer

/** Foreground holder for [ModelRuntime]. The process keeps the model mapped while this runs. */
class ModelRuntimeService : Service() {
    private var promoted = false
    private var promotedFgsType = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Satisfy a foreground start before any other work. If Android denies foreground
        // promotion here (mAllowStartForeground == false), onStartCommand handles fallback cleanly.
        val starting = RuntimeNotice.of(
            RuntimeNotice.Kind.LOADING,
            "Model runtime",
            "Starting…",
            false,
            0,
            0,
            "",
            false,
            RuntimeNotice.Action.OPEN,
        )
        promote(RuntimeNotifications.build(this, starting, "", ""), starting)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val runtime = (application as Lfm3PocketApplication).modelRuntime()
        var notice = runtime.currentNotice()
        if (notice.kind == RuntimeNotice.Kind.HIDDEN) {
            notice = RuntimeNotice.of(
                RuntimeNotice.Kind.LOADING,
                "Model runtime",
                "Starting…",
                false,
                0,
                0,
                "",
                false,
                RuntimeNotice.Action.OPEN,
            )
        }
        val active = promote(
            RuntimeNotifications.build(this, notice, runtime.conversationId(), runtime.historyTitle()),
            notice,
        )
        if (active) {
            runtime.serviceReady(this)
        } else {
            runtime.serviceStartRefused(this)
        }
        if (intent != null && intent.action != null) {
            var ask: String? = null
            if (ACTION_ASK == intent.action) {
                val remote = RemoteInput.getResultsFromIntent(intent)
                if (remote != null) {
                    val value = remote.getCharSequence(RuntimeNotifications.REMOTE_ASK_KEY)
                    ask = value?.toString()
                }
            }
            runtime.onServiceAction(intent.action, intent.getStringExtra(EXTRA_PROPOSAL_ID), ask)
        }
        if (!active && !promoted) {
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        (application as Lfm3PocketApplication).modelRuntime().onServiceTimeout()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        (application as Lfm3PocketApplication).modelRuntime().unload("recents", null)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        (application as Lfm3PocketApplication).modelRuntime().serviceGone(this)
        super.onDestroy()
    }

    // @JvmName keeps the exact JVM name: internal members are otherwise name-mangled,
    // which would break the Java caller in ModelRuntime.
    @JvmName("render")
    internal fun render(notification: Notification, notice: RuntimeNotice?) {
        val target = notice ?: RuntimeNotice.hidden()
        if (promoted && requestedFgsType(this, target) == promotedFgsType) {
            try {
                val manager = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
                if (manager != null) {
                    manager.notify(RuntimeNotifications.NOTIFICATION_ID, notification)
                    return
                }
            } catch (_: SecurityException) {
                // Fall back to promote() if posting directly is rejected.
            }
        }
        if (!promote(notification, target) && !promoted) {
            stopSelf()
        }
    }

    @JvmName("stopNow")
    internal fun stopNow() {
        if (promoted) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            promoted = false
            promotedFgsType = -1
        }
        stopSelf()
    }

    private fun promote(notification: Notification, notice: RuntimeNotice?): Boolean {
        val ok: Boolean
        val requestedType = requestedFgsType(this, notice)
        if (Build.VERSION.SDK_INT >= 34 &&
            AndroidPermissionGate.requiresExplicitForegroundServiceType(Build.VERSION.SDK_INT)
        ) {
            ok = promoteWithFallback(
                Build.VERSION.SDK_INT,
                requestedType,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                IntConsumer { type ->
                    startForeground(RuntimeNotifications.NOTIFICATION_ID, notification, type)
                },
                Runnable {
                    startForeground(RuntimeNotifications.NOTIFICATION_ID, notification)
                },
            )
        } else {
            ok = promoteWithFallback(
                Build.VERSION.SDK_INT,
                0,
                0,
                IntConsumer {
                    startForeground(RuntimeNotifications.NOTIFICATION_ID, notification)
                },
                Runnable {
                    startForeground(RuntimeNotifications.NOTIFICATION_ID, notification)
                },
            )
        }
        if (ok) {
            promoted = true
            promotedFgsType = requestedType
        } else {
            recordPromotionRefused()
        }
        return ok
    }

    @Suppress("TooGenericExceptionCaught") // Mechanical conversion; preserves Java catch-Throwable guard.
    private fun recordPromotionRefused() {
        try {
            (application as Lfm3PocketApplication).diagnostics().record(
                LocalDiagnostics.Kind.STRESS,
                0L,
                "fgs startForeground refused",
            )
        } catch (_: Throwable) {
            // Diagnostics must never mask service lifecycle handling.
        }
    }

    companion object {
        private fun requestedFgsType(context: android.content.Context, notice: RuntimeNotice?): Int {
            if (Build.VERSION.SDK_INT < 34 ||
                !AndroidPermissionGate.requiresExplicitForegroundServiceType(Build.VERSION.SDK_INT)
            ) {
                return 0
            }
            val mediaPlayback = notice != null && notice.mediaPlayback
            val micCapture = notice != null && notice.microphoneCapture
            return AndroidPermissionGate.computeRuntimeFgsTypeMask(
                Build.VERSION.SDK_INT,
                mediaPlayback,
                micCapture,
                AndroidPermissionGate.hasRecordAudioPermission(context),
            )
        }

        internal const val ACTION_STOP = "com.notcherry.lfm3pocket.action.STOP_TURN"
        internal const val ACTION_UNLOAD = "com.notcherry.lfm3pocket.action.UNLOAD_MODEL"
        internal const val ACTION_APPROVE = "com.notcherry.lfm3pocket.action.APPROVE_TOOL"
        internal const val ACTION_REJECT = "com.notcherry.lfm3pocket.action.REJECT_TOOL"
        internal const val ACTION_ASK = "com.notcherry.lfm3pocket.action.ASK_FROM_NOTIFICATION"
        internal const val ACTION_TALK = "com.notcherry.lfm3pocket.action.VOICE_TALK"
        internal const val EXTRA_PROPOSAL_ID = "proposal_id"

        /**
         * Promotes to foreground while guarding against Android 12+
         * `ForegroundServiceStartNotAllowedException` (extends [IllegalStateException])
         * and Android 14+ [SecurityException] on restricted FGS types.
         */
        @JvmStatic
        @JvmName("promoteWithFallback")
        @Suppress("ReturnCount") // Mechanical conversion; preserves Java fallback control flow.
        internal fun promoteWithFallback(
            sdkInt: Int,
            requestedType: Int,
            fallbackType: Int,
            startWithType: IntConsumer,
            startLegacy: Runnable,
        ): Boolean {
            if (sdkInt >= 34) {
                try {
                    startWithType.accept(requestedType)
                    return true
                } catch (_: IllegalStateException) {
                    return promoteFallback(requestedType, fallbackType, startWithType)
                } catch (_: SecurityException) {
                    return promoteFallback(requestedType, fallbackType, startWithType)
                }
            }
            try {
                startLegacy.run()
                return true
            } catch (_: IllegalStateException) {
                return false
            } catch (_: SecurityException) {
                return false
            }
        }

        private fun promoteFallback(
            requestedType: Int,
            fallbackType: Int,
            startWithType: IntConsumer,
        ): Boolean {
            if (requestedType == fallbackType) {
                return false
            }
            try {
                startWithType.accept(fallbackType)
                return true
            } catch (_: IllegalStateException) {
                return false
            } catch (_: SecurityException) {
                return false
            }
        }
    }
}
