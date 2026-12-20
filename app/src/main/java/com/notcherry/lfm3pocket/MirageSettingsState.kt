package com.notcherry.lfm3pocket

/** User-visible status classes for the optional Mirage settings row. */
enum class MirageStatusKind {
    DOWNLOADING,
    MISSING,
    UNAVAILABLE,
    READY,
}

/**
 * Pure settings-state decisions. Download/select/remove stay usable when the
 * runtime is a stub or lacks DOTPROD so emulator smoke can exercise the row
 * while the status honestly reports that vision is unavailable.
 */
data class MirageSettingsState(
    val downloadEnabled: Boolean,
    val cancelEnabled: Boolean,
    val cancelVisible: Boolean,
    val pickEnabled: Boolean,
    val clearEnabled: Boolean,
    val runtimeAvailable: Boolean,
    val status: MirageStatusKind,
) {
    companion object {
        @JvmStatic
        fun compute(
            downloading: Boolean,
            hasPath: Boolean,
            storeReady: Boolean,
            runtimeAvailable: Boolean,
        ): MirageSettingsState {
            val status = when {
                downloading -> MirageStatusKind.DOWNLOADING
                !runtimeAvailable -> MirageStatusKind.UNAVAILABLE
                !hasPath && !storeReady -> MirageStatusKind.MISSING
                else -> MirageStatusKind.READY
            }
            return MirageSettingsState(
                downloadEnabled = !downloading && !storeReady,
                cancelEnabled = downloading,
                cancelVisible = downloading,
                pickEnabled = !downloading,
                clearEnabled = !downloading && (hasPath || storeReady),
                runtimeAvailable = runtimeAvailable,
                status = status,
            )
        }
    }
}
