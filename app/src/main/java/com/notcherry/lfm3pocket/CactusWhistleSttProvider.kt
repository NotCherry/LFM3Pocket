package com.notcherry.lfm3pocket

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/** Optional on-device STT provider backed by the Cactus runtime and Whistle model. */
class CactusWhistleSttProvider : SttProvider {
    override fun mode(): SpeechInputMode = SpeechInputMode.CACTUS_WHISTLE_STT

    override fun displayName(context: Context?): String =
        if (context == null) "Cactus Whistle STT" else context.getString(R.string.speech_input_cactus_whistle)

    override fun availability(context: Context?): SttAvailability {
        val modelPath = RuntimePreferences(context).cactusWhistleModelPath()
        val nativeAvail = CactusWhistleBridge.availability(modelPath)
        if (!nativeAvail.available) return nativeAvail
        return SttAvailability.ready()
    }

    override fun transcribe(context: Context?, wavFile: File?, cancelled: AtomicBoolean?): SttResult {
        if (cancelled != null && cancelled.get()) return SttResult.cancelled()
        if (context == null) {
            return SttResult.unavailable("Cactus Whistle STT is unavailable")
        }
        if (wavFile == null || !wavFile.isFile) {
            return SttResult.error("Voice recording is unavailable")
        }
        val modelPath = RuntimePreferences(context).cactusWhistleModelPath()
        val avail = CactusWhistleBridge.availability(modelPath)
        if (!avail.available) return SttResult.unavailable(avail.message)
        return try {
            val pcm = readWav16kMonoFloat(wavFile)
            if (cancelled != null && cancelled.get()) return SttResult.cancelled()
            if (pcm.isEmpty()) return SttResult.empty("No speech detected")
            CactusWhistleBridge.transcribe(modelPath, pcm, cancelled)
        } catch (e: IOException) {
            SttResult.error("Could not read voice recording: " + e.message)
        } catch (e: IllegalArgumentException) {
            SttResult.error(e.message)
        } catch (t: Throwable) {
            SttResult.error("Cactus transcription failed: " + t.message)
        }
    }

    companion object {
        /** Decodes a 16 kHz mono PCM16 WAV into normalized float samples in [-1, 1]. */
        @JvmStatic
        @Throws(IOException::class)
        fun readWav16kMonoFloat(wavFile: File): FloatArray {
            val bytes = readAll(wavFile)
            if (bytes.size <= 44) throw IllegalArgumentException("Voice recording is empty")
            if ("RIFF" != ascii(bytes, 0, 4) || "WAVE" != ascii(bytes, 8, 4)) {
                throw IllegalArgumentException("Voice recording is not a WAV file")
            }
            var fmtOffset = -1
            var dataOffset = -1
            var dataSize = 0
            var pos = 12
            while (pos + 8 <= bytes.size) {
                val id = ascii(bytes, pos, 4)
                val size = leInt(bytes, pos + 4)
                if (pos + 8 + size > bytes.size) break
                if ("fmt " == id) fmtOffset = pos + 8
                if ("data" == id) {
                    dataOffset = pos + 8
                    dataSize = size
                    break
                }
                pos += 8 + size + (size and 1)
            }
            if (fmtOffset < 0 || dataOffset < 0) {
                throw IllegalArgumentException("Voice recording is incomplete")
            }
            val audioFormat = leShort(bytes, fmtOffset)
            val channels = leShort(bytes, fmtOffset + 2)
            val sampleRate = leInt(bytes, fmtOffset + 4)
            val bitsPerSample = leShort(bytes, fmtOffset + 14)
            if (audioFormat != 1 || channels != 1 || sampleRate != 16_000 || bitsPerSample != 16) {
                throw IllegalArgumentException("Cactus Whistle expects 16 kHz mono PCM16 audio")
            }
            val samples = minOf(dataSize, bytes.size - dataOffset) / 2
            val out = FloatArray(maxOf(0, samples))
            val buf = ByteBuffer.wrap(bytes, dataOffset, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until samples) {
                val s = buf.getShort()
                out[i] = maxOf(-1f, minOf(1f, s / 32768f))
            }
            return out
        }

        @Throws(IOException::class)
        private fun readAll(file: File): ByteArray {
            FileInputStream(file).use { input ->
                val data = ByteArray(maxOf(0L, file.length()).toInt())
                var offset = 0
                while (offset < data.size) {
                    val read = input.read(data, offset, data.size - offset)
                    if (read < 0) break
                    offset += read
                }
                if (offset == data.size) return data
                val out = ByteArray(offset)
                System.arraycopy(data, 0, out, 0, offset)
                return out
            }
        }

        private fun ascii(bytes: ByteArray, offset: Int, len: Int): String =
            String(bytes, offset, len, StandardCharsets.US_ASCII)

        private fun leInt(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)

        private fun leShort(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }
}
