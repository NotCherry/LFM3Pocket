package com.notcherry.lfm3pocket

/** Whether an STT provider can run locally on this device right now. */
class SttAvailability(
    @JvmField val available: Boolean,
    message: String?,
) {
    @JvmField
    val message: String = message ?: ""

    companion object {
        @JvmStatic
        fun ready(): SttAvailability = SttAvailability(true, "")

        @JvmStatic
        fun unavailable(message: String?): SttAvailability = SttAvailability(false, message)
    }
}
