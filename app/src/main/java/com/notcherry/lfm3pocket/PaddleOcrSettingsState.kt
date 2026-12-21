@file:Suppress("ReturnCount", "LongParameterList")
package com.notcherry.lfm3pocket

/** User-visible status classes for the optional PaddleOCR settings row. */
enum class PaddleOcrStatusKind {
    /** No verified model pin exists yet; nothing can be downloaded. */
    PIN_REQUIRED,
    DOWNLOADING,
    MISSING,
    UNAVAILABLE,
    READY,
}

/**
 * Pure settings-state decisions for the quality-OCR pack, mirroring
 * [MirageSettingsState] with one addition: while the manifest is unpinned
 * (prep state, ADR 0072 draft) the row reports [PaddleOcrStatusKind.PIN_REQUIRED]
 * and download stays disabled — there is no verified file to fetch, and the
 * UI must not offer one. Removing a stray pack stays possible in every
 * state. Once pinned, a stub runtime still allows managing the pack file
 * while honestly reporting unavailable, exactly like Mirage.
 */
data class PaddleOcrSettingsState(
    val downloadEnabled: Boolean,
    val cancelEnabled: Boolean,
    val cancelVisible: Boolean,
    val removeEnabled: Boolean,
    val runtimeAvailable: Boolean,
    val pinned: Boolean,
    val status: PaddleOcrStatusKind,
) {
    companion object {
        @JvmStatic
        @JvmOverloads
        fun compute(
            downloading: Boolean,
            packReady: Boolean,
            runtimeAvailable: Boolean,
            pinned: Boolean = PaddleOcrModelManifest.isPinned,
        ): PaddleOcrSettingsState {
            val status = when {
                !pinned -> PaddleOcrStatusKind.PIN_REQUIRED
                downloading -> PaddleOcrStatusKind.DOWNLOADING
                !runtimeAvailable -> PaddleOcrStatusKind.UNAVAILABLE
                !packReady -> PaddleOcrStatusKind.MISSING
                else -> PaddleOcrStatusKind.READY
            }
            return PaddleOcrSettingsState(
                downloadEnabled = pinned && !downloading && !packReady,
                cancelEnabled = downloading,
                cancelVisible = downloading,
                removeEnabled = !downloading && packReady,
                runtimeAvailable = runtimeAvailable,
                pinned = pinned,
                status = status,
            )
        }
    }
}
