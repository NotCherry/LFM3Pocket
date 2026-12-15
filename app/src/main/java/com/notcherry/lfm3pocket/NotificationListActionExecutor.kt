package com.notcherry.lfm3pocket

import java.util.function.BooleanSupplier
import java.util.function.Supplier

/** Executes list_notifications against an opt-in, allowlisted notification snapshot. */
class NotificationListActionExecutor(
    preferences: Supplier<RuntimePreferences>?,
    snapshotProvider: SnapshotProvider?,
    systemAccessEnabled: BooleanSupplier?,
    componentDeclared: BooleanSupplier?,
) : AndroidActionExecutor {
    fun interface SnapshotProvider {
        /** Returns active notifications or null when the listener is unavailable/unbound. */
        fun activeNotifications(): List<NotificationAccess.Entry?>?
    }

    private val preferences: Supplier<RuntimePreferences>
    private val snapshotProvider: SnapshotProvider
    private val systemAccessEnabled: BooleanSupplier
    private val componentDeclared: BooleanSupplier

    constructor(
        preferences: Supplier<RuntimePreferences>?,
        snapshotProvider: SnapshotProvider?,
        systemAccessEnabled: BooleanSupplier?,
    ) : this(preferences, snapshotProvider, systemAccessEnabled, BooleanSupplier { true })

    init {
        val missing = preferences == null || snapshotProvider == null
        require(!missing && systemAccessEnabled != null && componentDeclared != null) {
            "Missing notification access dependencies"
        }
        this.preferences = preferences
        this.snapshotProvider = snapshotProvider
        this.systemAccessEnabled = systemAccessEnabled
        this.componentDeclared = componentDeclared
    }

    override fun execute(
        approvedToolName: String?,
        validatedArguments: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        if ("list_notifications" != approvedToolName) {
            return AndroidActionExecutor.ActionResult(false, "UNKNOWN_TOOL", "This Android action is not enabled.")
        }
        return executeNotificationQuery(validatedArguments)
    }

    private fun executeNotificationQuery(
        arguments: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        val gate = validateAccessGate()
        val error = gate.error
        if (error != null) return error
        val snapshot = safeReadSnapshot()
        return if (snapshot == null) {
            AndroidActionExecutor.ActionResult(
                false,
                "NOTIFICATION_LISTENER_UNBOUND",
                "Notification listener is not available. Enable system notification access and try again.",
            )
        } else {
            filterAndFormat(snapshot, gate.allowlist ?: emptySet(), arguments)
        }
    }

    private fun validateAccessGate(): AccessGateResult {
        val declared = safeGetBoolean(componentDeclared)
        val prefs = if (declared) safeGetPreferences() else null
        return when {
            !declared -> AccessGateResult(
                error = AndroidActionExecutor.ActionResult(
                    false,
                    "NOTIFICATION_LISTENER_NOT_IN_BUILD",
                    "Notification summaries are not available in this build.",
                ),
            )
            prefs == null -> AccessGateResult(
                error = AndroidActionExecutor.ActionResult(
                    false,
                    "NOTIFICATION_ACCESS_UNAVAILABLE",
                    "Notification access settings are unavailable.",
                ),
            )
            !prefs.notificationAccessEnabled() -> AccessGateResult(
                error = AndroidActionExecutor.ActionResult(
                    false,
                    "NOTIFICATION_ACCESS_DISABLED",
                    "Notification access is off. Enable it in Settings and grant system notification access.",
                ),
            )
            prefs.notificationAllowlist().isEmpty() -> AccessGateResult(
                error = AndroidActionExecutor.ActionResult(
                    false,
                    "NOTIFICATION_ALLOWLIST_EMPTY",
                    "No apps are allowed for notification access. Add at least one app in Settings.",
                ),
            )
            !safeGetBoolean(systemAccessEnabled) -> AccessGateResult(
                error = AndroidActionExecutor.ActionResult(
                    false,
                    "NOTIFICATION_LISTENER_DISABLED",
                    "System notification access is not enabled for Hanami. Open system settings to enable it.",
                ),
            )
            else -> AccessGateResult(allowlist = prefs.notificationAllowlist())
        }
    }

    private fun filterAndFormat(
        snapshot: List<NotificationAccess.Entry?>,
        allowlist: Set<String>,
        arguments: Map<String, String>?,
    ): AndroidActionExecutor.ActionResult {
        var limit = NotificationAccess.DEFAULT_LIMIT
        var packageFilter = ""
        if (arguments != null) {
            val rawLimit = arguments["limit"]
            if (!rawLimit.isNullOrEmpty()) {
                limit = try {
                    rawLimit.toInt()
                } catch (_: NumberFormatException) {
                    NotificationAccess.DEFAULT_LIMIT
                }
            }
            val rawPackage = arguments["package"]
            if (rawPackage != null) packageFilter = rawPackage
        }
        if (packageFilter.isNotEmpty() && !allowlist.contains(packageFilter)) {
            return AndroidActionExecutor.ActionResult(
                false,
                "PACKAGE_NOT_ALLOWED",
                "The requested package is not in the notification allowlist.",
            )
        }
        val filtered = NotificationAccess.filter(snapshot, allowlist, packageFilter, limit)
        return AndroidActionExecutor.ActionResult(
            true,
            "NOTIFICATIONS_LISTED",
            NotificationAccess.formatResult(filtered, packageFilter),
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private fun safeGetBoolean(supplier: BooleanSupplier): Boolean =
        try {
            supplier.asBoolean
        } catch (_: RuntimeException) {
            false
        }

    @Suppress("TooGenericExceptionCaught")
    private fun safeGetPreferences(): RuntimePreferences? =
        try {
            preferences.get()
        } catch (_: RuntimeException) {
            null
        }

    @Suppress("TooGenericExceptionCaught")
    private fun safeReadSnapshot(): List<NotificationAccess.Entry?>? =
        try {
            snapshotProvider.activeNotifications()
        } catch (_: RuntimeException) {
            null
        }

    private class AccessGateResult(
        val allowlist: Set<String>? = null,
        val error: AndroidActionExecutor.ActionResult? = null,
    )
}
