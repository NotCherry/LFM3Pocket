package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** On-device speech-to-text backend. Implementations must never use network access. */
interface SttProvider {
    fun mode(): SpeechInputMode

    /** Human-readable name for settings/UI. */
    fun displayName(context: Context?): String

    /** Static/local availability check (runtime/model present). */
    fun availability(context: Context?): SttAvailability

    /**
     * Transcribe a 16 kHz mono PCM16 WAV recording. Implementations must honor cancellation,
     * delete no caller-owned files, and return a non-null result.
     */
    fun transcribe(context: Context?, wavFile: File?, cancelled: AtomicBoolean?): SttResult
}
