package com.notcherry.lfm3pocket

/** Free-space and metered-network checks before starting a model download. */
object ModelDownloadPolicies {
    /** Extra headroom on top of the expected payload so temp files and metadata fit. */
    const val FREE_SPACE_MARGIN_BYTES: Long = 8L * 1024L * 1024L

    fun interface UsableSpace {
        fun usableBytes(path: String): Long
    }

    fun interface MeteredNetwork {
        fun isActiveNetworkMetered(): Boolean
    }

    @JvmStatic
    fun hasSufficientSpace(space: UsableSpace, filesDirPath: String, expectedBytes: Long): Boolean {
        val required = expectedBytes + FREE_SPACE_MARGIN_BYTES
        return space.usableBytes(filesDirPath) >= required
    }

    @JvmStatic
    fun shouldConfirmMetered(network: MeteredNetwork, userConfirmedMetered: Boolean): Boolean =
        network.isActiveNetworkMetered() && !userConfirmedMetered
}
