package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Optional on-device STT provider backed by the spelabs-ai/tstt C99 engine. */
class TsttSttProvider : SttProvider {
    override fun mode(): SpeechInputMode = SpeechInputMode.TSTT_STT

    override fun displayName(context: Context?): String =
        context?.getString(R.string.speech_input_tstt) ?: "tstt STT"

    override fun availability(context: Context?): SttAvailability {
        val modelPath = RuntimePreferences(context).tsttModelPath()
        val nativeAvail = TsttBridge.availability(modelPath)
        return if (!nativeAvail.available) nativeAvail else SttAvailability.ready()
    }

    override fun transcribe(context: Context?, wavFile: File?, cancelled: AtomicBoolean?): SttResult =
        when {
            cancelled != null && cancelled.get() -> SttResult.cancelled()
            context == null -> SttResult.unavailable("tstt STT is unavailable")
            wavFile == null || !wavFile.isFile -> SttResult.error("Voice recording is unavailable")
            else -> transcribeValidated(context, wavFile, cancelled)
        }

    @Suppress("TooGenericExceptionCaught") // Preserves OOM/native-error containment per AGENTS.md.
    private fun transcribeValidated(
        context: Context,
        wavFile: File,
        cancelled: AtomicBoolean?,
    ): SttResult {
        val modelPath = RuntimePreferences(context).tsttModelPath()
        val avail = TsttBridge.availability(modelPath)
        if (!avail.available) return SttResult.unavailable(avail.message)
        return try {
            val pcm = CactusWhistleSttProvider.readWav16kMonoFloat(wavFile)
            when {
                cancelled != null && cancelled.get() -> SttResult.cancelled()
                pcm.isEmpty() -> SttResult.empty("No speech detected")
                else -> TsttBridge.transcribe(modelPath, pcm, cancelled)
            }
        } catch (e: IOException) {
            SttResult.error("Could not read voice recording: ${e.message}")
        } catch (e: IllegalArgumentException) {
            SttResult.error(e.message)
        } catch (t: Throwable) {
            SttResult.error("tstt transcription failed: ${t.message}")
        }
    }
}
