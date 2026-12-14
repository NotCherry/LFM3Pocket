package com.notcherry.lfm3pocket

/** What the ongoing model notification should show. Plain data so tests need no Android. */
@Suppress("LongParameterList") // Preserves existing Java constructor & factory signatures during Stage 1 conversion.
class RuntimeNotice private constructor(
    @JvmField val kind: Kind,
    @JvmField val title: String?,
    @JvmField val text: String?,
    @JvmField val actions: Array<out Action>,
    @JvmField val publicLockScreen: Boolean,
    @JvmField val progress: Int,
    @JvmField val progressMax: Int,
    proposalId: String?,
    /** True while spoken audio is actually playing, so the service may add the mediaPlayback type. */
    @JvmField val mediaPlayback: Boolean,
    /** True while a voice-action microphone capture window is active. */
    @JvmField val microphoneCapture: Boolean,
) {
    enum class Kind {
        HIDDEN,
        LOADING,
        GENERATING,
        SPEAKING,
        LISTENING,
        RESIDENT,
        APPROVAL,
    }

    enum class Action {
        STOP,
        UNLOAD,
        OPEN,
        ASK,
        TALK,
        REVIEW,
        APPROVE,
        REJECT,
    }

    @JvmField
    val proposalId: String = proposalId ?: ""

    companion object {
        @JvmStatic
        fun hidden(): RuntimeNotice =
            RuntimeNotice(Kind.HIDDEN, "", "", emptyArray(), false, 0, 0, "", false, false)

        @JvmStatic
        @Suppress("LongParameterList")
        fun of(
            kind: Kind,
            title: String?,
            text: String?,
            publicLockScreen: Boolean,
            progress: Int,
            progressMax: Int,
            proposalId: String?,
            mediaPlayback: Boolean,
            vararg actions: Action,
        ): RuntimeNotice = of(
            kind,
            title,
            text,
            publicLockScreen,
            progress,
            progressMax,
            proposalId,
            mediaPlayback,
            false,
            *actions,
        )

        @JvmStatic
        @Suppress("LongParameterList")
        fun of(
            kind: Kind,
            title: String?,
            text: String?,
            publicLockScreen: Boolean,
            progress: Int,
            progressMax: Int,
            proposalId: String?,
            mediaPlayback: Boolean,
            microphoneCapture: Boolean,
            vararg actions: Action,
        ): RuntimeNotice = RuntimeNotice(
            kind,
            title,
            text,
            actions,
            publicLockScreen,
            progress,
            progressMax,
            proposalId,
            mediaPlayback,
            microphoneCapture,
        )
    }
}
