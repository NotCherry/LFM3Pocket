package com.notcherry.lfm3pocket

/** Result of a local speech-to-text transcription attempt. */
class SttResult private constructor(
    status: Status?,
    text: String?,
    message: String?,
) {
    enum class Status {
        OK,
        EMPTY,
        CANCELLED,
        UNAVAILABLE,
        ERROR,
    }

    @JvmField
    val status: Status = status ?: Status.ERROR

    @JvmField
    val text: String = text ?: ""

    @JvmField
    val message: String = message ?: ""

    fun isOk(): Boolean = status == Status.OK && text.isNotEmpty()

    companion object {
        @JvmStatic
        fun ok(text: String?): SttResult {
            val value = text?.trim { it <= ' ' } ?: ""
            if (value.isEmpty()) return empty("No speech detected")
            return SttResult(Status.OK, value, "")
        }

        @JvmStatic
        fun empty(message: String?): SttResult = SttResult(Status.EMPTY, "", message)

        @JvmStatic
        fun cancelled(): SttResult = SttResult(Status.CANCELLED, "", "Transcription cancelled")

        @JvmStatic
        fun unavailable(message: String?): SttResult = SttResult(Status.UNAVAILABLE, "", message)

        @JvmStatic
        fun error(message: String?): SttResult = SttResult(Status.ERROR, "", message)
    }
}
