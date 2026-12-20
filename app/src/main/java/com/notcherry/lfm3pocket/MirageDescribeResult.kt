package com.notcherry.lfm3pocket

/** Availability of the optional Cactus Mirage vision bridge for a model path. */
data class MirageAvailability(
    @JvmField val available: Boolean,
    @JvmField val message: String,
) {
    companion object {
        @JvmStatic
        fun ready(): MirageAvailability = MirageAvailability(available = true, message = "")

        @JvmStatic
        fun unavailable(message: String): MirageAvailability =
            MirageAvailability(available = false, message = message)
    }
}

/** Typed outcome of a Mirage describe call so callers never parse nulls or exceptions. */
sealed class MirageDescribeResult {
    data class Success(val record: MirageRecord) : MirageDescribeResult()

    data class Error(val message: String) : MirageDescribeResult()

    data class Unavailable(val message: String) : MirageDescribeResult()
}
