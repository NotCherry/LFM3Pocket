package com.notcherry.lfm3pocket

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.regex.Pattern

/** Bounded preflight only. Native loading remains authoritative for tensors and runtime support. */
@Suppress("TooManyFunctions") // Mechanical conversion; preserves the Java surface.
object GgufSelection {
    private const val HEADER_LIMIT: Long = 64L * 1024 * 1024
    private val FAMILY: Pattern =
        Pattern.compile("(?i)lfm3[- _]?(omni|vl|audio)[- _]?(\\d+(?:\\.\\d+)?b)")

    /** Lightweight parsed GGUF summary for model/projector library metadata and auto-matching. */
    class MetadataSummary(
        architecture: String?,
        familyId: String?,
        familyLabel: String?,
        @JvmField val embeddingDim: Long,
        @JvmField val hasVision: Boolean,
        @JvmField val hasAudio: Boolean,
    ) {
        @JvmField
        val architecture: String = architecture ?: ""

        @JvmField
        val familyId: String = familyId ?: ""

        @JvmField
        val familyLabel: String = familyLabel ?: ""
    }

    @JvmStatic
    @Throws(IOException::class)
    fun inspectSummary(file: File?): MetadataSummary =
        openReadOnlyChannel(file).use { channel -> inspectSummary(channel) }

    @JvmStatic
    @Throws(IOException::class)
    fun inspectSummary(channel: FileChannel?): MetadataSummary =
        summaryFromMetadata(inspect(channel))

    private fun summaryFromMetadata(metadata: Map<String, Any?>): MetadataSummary {
        val arch = strMeta(metadata, "general.architecture")
        val familyId = identity(metadata)
        val familyLabel = buildFamilyLabel(metadata, familyId)
        var dim = 0L
        if ("lfm3" == arch) {
            dim = longMeta(metadata, "lfm3.embedding_length")
        } else if ("clip" == arch) {
            dim = longMeta(metadata, "clip.vision.projection_dim")
            if (dim <= 0L) dim = longMeta(metadata, "clip.audio.projection_dim")
        }
        val vision = "lfm3vl" == metadata["clip.vision.projector_type"]
        val audio = "lfm3a" == metadata["clip.audio.projector_type"]
        return MetadataSummary(arch, familyId, familyLabel, dim, vision, audio)
    }

    @JvmStatic
    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    fun isCompatible(model: MetadataSummary?, projector: MetadataSummary?): Boolean {
        if (model == null || projector == null) return false
        if ("lfm3" != model.architecture || "clip" != projector.architecture) return false
        if (!projector.hasVision && !projector.hasAudio) return false
        return isCompatible(
            model.familyId,
            model.embeddingDim,
            projector.familyId,
            projector.embeddingDim,
        )
    }

    @JvmStatic
    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    fun isCompatible(
        modelFamilyId: String?,
        modelDim: Long,
        projectorFamilyId: String?,
        projectorDim: Long,
    ): Boolean {
        if (modelFamilyId == null || modelFamilyId.isEmpty()) return false
        if (projectorFamilyId == null || projectorFamilyId.isEmpty()) return false
        if (modelFamilyId != projectorFamilyId) return false
        return modelDim <= 0L || projectorDim <= 0L || modelDim == projectorDim
    }

    private fun strMeta(metadata: Map<String, Any?>, key: String): String {
        val value = metadata[key]
        // Java String.trim() strips chars <= ' '; Kotlin trim() strips Unicode whitespace.
        return if (value is String) value.trim { it <= ' ' } else ""
    }

    private fun longMeta(metadata: Map<String, Any?>, key: String): Long {
        val value = metadata[key]
        return if (value is Number) value.toLong() else 0L
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java guard returns.
    private fun buildFamilyLabel(metadata: Map<String, Any?>, familyId: String): String {
        if (familyId.isNotEmpty()) {
            val m = Pattern.compile("^(omni|vl|audio)(\\d+(?:\\.\\d+)?b)$").matcher(familyId)
            if (m.matches()) {
                val tag = m.group(1)
                val niceTag = if ("vl" == tag) "VL" else if ("omni" == tag) "Omni" else "Audio"
                return "LFM3-" + niceTag + " " + m.group(2).uppercase(Locale.ROOT)
            }
        }
        val basename = strMeta(metadata, "general.basename")
        val sizeLabel = strMeta(metadata, "general.size_label")
        if (basename.isNotEmpty() && sizeLabel.isNotEmpty()) return "$basename $sizeLabel"
        if (basename.isNotEmpty()) return basename
        return strMeta(metadata, "general.name")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun validate(model: File?, projector: File?) {
        openReadOnlyChannel(model).use { modelCh ->
            if (projector == null) {
                validate(modelCh, null)
                return
            }
            openReadOnlyChannel(projector).use { projCh ->
                validate(modelCh, projCh)
            }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun validate(model: FileChannel?, projector: FileChannel?) {
        val text = inspect(model)
        val media = if (projector == null) null else inspect(projector)
        validateMetadata(text, media)
    }

    @Throws(IOException::class)
    private fun validateMetadata(text: Map<String, Any?>, media: Map<String, Any?>?) {
        if ("lfm3" != text["general.architecture"]) {
            throw IOException(
                "Select an LFM3 language model, not a projector or another architecture",
            )
        }
        if (media == null) return // Text-only use is explicit, with no modality claims.
        if ("clip" != media["general.architecture"]) {
            throw IOException("Select a multimodal projector, not a language model")
        }
        val identity = identity(text)
        if (identity.isEmpty() || identity != identity(media)) {
            throw IOException(
                "Cannot verify matching model/projector family and size from GGUF metadata",
            )
        }
        val supported = "lfm3vl" == media["clip.vision.projector_type"] ||
            "lfm3a" == media["clip.audio.projector_type"]
        if (!supported) throw IOException("Projector is not an LFM3 input projector")
        val embedding = text["lfm3.embedding_length"]
        if (embedding !is Number || embedding.toLong() <= 0L) {
            throw IOException("Missing model embedding dimension")
        }
        for (key in arrayOf("clip.vision.projection_dim", "clip.audio.projection_dim")) {
            val dimension = media[key]
            if (dimension is Number && dimension.toLong() != embedding.toLong()) {
                throw IOException("Projector output dimension does not match the language model")
            }
        }
    }

    private fun identity(metadata: Map<String, Any?>): String {
        // Java Map.getOrDefault returns a present-but-null value as null (concatenated as
        // "null"); Kotlin's getOrDefault extension would substitute the default instead.
        val candidate = "${metaOrDefault(metadata, "general.basename")}-" +
            "${metaOrDefault(metadata, "general.size_label")} " +
            "${metaOrDefault(metadata, "general.name")} " +
            "${metaOrDefault(metadata, "general.base_model.0.name")}"
        val match = FAMILY.matcher(candidate)
        return if (match.find()) {
            (match.group(1) + match.group(2)).lowercase(Locale.ROOT)
        } else {
            ""
        }
    }

    private fun metaOrDefault(metadata: Map<String, Any?>, key: String): Any? =
        if (metadata.containsKey(key)) metadata[key] else ""

    @Throws(IOException::class)
    private fun openReadOnlyChannel(file: File?): FileChannel {
        if (file == null || !file.isFile) {
            throw IOException("Selected GGUF is missing or unreadable")
        }
        return FileChannel.open(file.toPath(), StandardOpenOption.READ)
    }

    @JvmStatic
    @JvmName("inspect")
    @Throws(IOException::class)
    internal fun inspect(file: File?): Map<String, @JvmSuppressWildcards Any?> =
        openReadOnlyChannel(file).use { channel -> inspect(channel) }

    @JvmStatic
    @JvmName("inspect")
    @Throws(IOException::class)
    @Suppress(
        "ComplexCondition",
        "CyclomaticComplexMethod",
        "LongMethod",
        "NestedBlockDepth",
        "ReturnCount",
    ) // Mechanical conversion; preserves the Java parsing flow.
    internal fun inspect(channel: FileChannel?): Map<String, @JvmSuppressWildcards Any?> {
        if (channel == null) throw IOException("Selected GGUF is missing or unreadable")
        val input = ChannelReader(channel)
        try {
            if (input.readIntBE() != 0x47475546) /* ui-tokens: allow GGUF magic */ throw IOException("Not a GGUF file")
            val version = u32(input)
            if (version != 2L && version != 3L) throw IOException("Unsupported GGUF version")
            val tensors = bounded(u64(input), 100000L, "tensor count")
            val entries = bounded(u64(input), 100000L, "metadata count")
            if (tensors == 0L) throw IOException("GGUF contains no model tensors")
            val metadata = HashMap<String, Any?>()
            val keys = HashSet<String>()
            for (index in 0L until entries) {
                val key = string(input, 1024L)
                if (!keys.add(key)) throw IOException("Duplicate GGUF metadata key")
                val type = u32(input).toInt()
                val keep = key == "general.architecture" || key == "general.name" ||
                    key == "general.basename" || key == "general.size_label" ||
                    key == "general.base_model.0.name" || key == "general.alignment" ||
                    key == "lfm3.embedding_length" || key.startsWith("clip.")
                val value = value(input, type, keep)
                if (keep) metadata[key] = value
                headerBound(input)
            }
            var maxEnd = 0L
            val alignmentValue = metadata["general.alignment"]
            val alignment = if (alignmentValue is Number) alignmentValue.toLong() else 32L
            if (alignment <= 0L || alignment > 4096L || (alignment and (alignment - 1L)) != 0L) {
                throw IOException("Invalid GGUF tensor alignment")
            }
            for (index in 0L until tensors) {
                string(input, 1024L)
                val dimensions = bounded(u32(input), 4L, "tensor dimensions")
                if (dimensions == 0L) throw IOException("Empty tensor shape")
                var elements = 1L
                for (d in 0L until dimensions) {
                    val n = u64(input)
                    if (n <= 0L || elements > Long.MAX_VALUE / n) {
                        throw IOException("Invalid tensor shape")
                    }
                    elements *= n
                }
                val type = u32(input)
                val offset = u64(input)
                if (offset < 0L || offset % alignment != 0L) {
                    throw IOException("Invalid tensor offset")
                }
                // Check complete extents for common LFM3 quantizations; native validates
                // all remaining types.
                var block = 1
                var bytes: Int
                when (type.toInt()) {
                    0 -> bytes = 4
                    1, 30 -> bytes = 2
                    2 -> {
                        block = 32
                        bytes = 18
                    }
                    3 -> {
                        block = 32
                        bytes = 20
                    }
                    6 -> {
                        block = 32
                        bytes = 22
                    }
                    7 -> {
                        block = 32
                        bytes = 24
                    }
                    8 -> {
                        block = 32
                        bytes = 34
                    }
                    10 -> {
                        block = 256
                        bytes = 84
                    }
                    11 -> {
                        block = 256
                        bytes = 110
                    }
                    12 -> {
                        block = 256
                        bytes = 144
                    }
                    13 -> {
                        block = 256
                        bytes = 176
                    }
                    14 -> {
                        block = 256
                        bytes = 210
                    }
                    else -> {
                        bytes = 1
                        elements = 1L
                    }
                }
                if (elements % block != 0L ||
                    elements / block > (Long.MAX_VALUE - offset) / bytes
                ) {
                    throw IOException("Invalid tensor extent")
                }
                maxEnd = maxOf(maxEnd, offset + elements / block * bytes)
                headerBound(input)
            }
            val dataStart = (input.filePointer() + alignment - 1L) / alignment * alignment
            if (dataStart > input.length() || maxEnd > input.length() - dataStart) {
                throw IOException("GGUF tensor data is truncated")
            }
            return metadata
        } catch (e: EOFException) {
            throw IOException("GGUF header is truncated", e)
        }
    }

    @Throws(IOException::class)
    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    // Mechanical conversion; preserves the Java type switch.
    private fun value(f: ChannelReader, type: Int, keep: Boolean): Any? {
        return when (type) {
            0 -> f.readUnsignedByte()
            1 -> f.readByte()
            2 -> f.readUnsignedShortLE()
            3 -> f.readShortLE()
            4 -> u32(f)
            5 -> u32(f).toInt()
            6 -> Float.fromBits(u32(f).toInt())
            7 -> {
                val b = f.readUnsignedByte()
                if (b > 1) throw IOException("Invalid GGUF boolean")
                b == 1
            }
            8 -> {
                if (keep) {
                    string(f, 4096L)
                } else {
                    skip(f, bounded(u64(f), HEADER_LIMIT, "string length"))
                    null
                }
            }
            9 -> {
                val elementType = u32(f).toInt()
                if (elementType < 0 || elementType > 12 || elementType == 9) {
                    throw IOException("Invalid GGUF array type")
                }
                val count = bounded(u64(f), 1000000L, "array length")
                for (i in 0L until count) {
                    value(f, elementType, false)
                    headerBound(f)
                }
                null
            }
            10, 11 -> u64(f)
            12 -> Double.fromBits(u64(f))
            else -> throw IOException("Unknown GGUF metadata type")
        }
    }

    @Throws(IOException::class)
    private fun string(f: ChannelReader, limit: Long): String {
        val n = bounded(u64(f), limit, "string length").toInt()
        val bytes = ByteArray(n)
        f.readFully(bytes)
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw IOException("Invalid UTF-8 metadata", e)
        }
    }

    @Throws(IOException::class)
    private fun skip(f: ChannelReader, n: Long) {
        if (n < 0L || n > f.length() - f.filePointer()) throw EOFException()
        f.seek(f.filePointer() + n)
    }

    @Throws(IOException::class)
    private fun bounded(n: Long, limit: Long, what: String): Long {
        if (n < 0L || n > limit) throw IOException("Invalid or excessive GGUF $what")
        return n
    }

    @Throws(IOException::class)
    private fun headerBound(f: ChannelReader) {
        if (f.filePointer() > HEADER_LIMIT) throw IOException("GGUF metadata exceeds safety limit")
    }

    @Throws(IOException::class)
    private fun u32(f: ChannelReader): Long = f.readU32LE()

    @Throws(IOException::class)
    private fun u64(f: ChannelReader): Long = f.readU64LE()

    /**
     * Buffered positional reader over [FileChannel] (`pread` + `fstat`).
     * Never mutates the channel's shared file offset and never opens `/proc/self/fd/N` by path.
     */
    private class ChannelReader(private val channel: FileChannel) {
        private val fileLength: Long = channel.size()
        private val buf: ByteArray = ByteArray(64 * 1024)
        private var bufStart: Long = 0L
        private var bufLen: Int = 0
        private var pos: Long = 0L

        fun filePointer(): Long = pos

        fun length(): Long = fileLength

        @Throws(IOException::class)
        fun seek(target: Long) {
            if (target < 0L) throw IOException("Negative GGUF seek")
            pos = target
        }

        @Throws(IOException::class)
        private fun ensureBuffered() {
            if (pos >= bufStart && pos < bufStart + bufLen) return
            if (pos >= fileLength) throw EOFException()
            bufStart = pos
            bufLen = 0
            val bb = ByteBuffer.wrap(buf)
            while (bufLen < buf.size && bufStart + bufLen < fileLength) {
                bb.limit(buf.size)
                bb.position(bufLen)
                val read = channel.read(bb, bufStart + bufLen)
                if (read <= 0) break
                bufLen += read
            }
            if (bufLen <= 0) throw EOFException()
        }

        @Throws(IOException::class)
        fun readUnsignedByte(): Int {
            ensureBuffered()
            val b = buf[(pos - bufStart).toInt()].toInt() and 0xFF
            pos++
            return b
        }

        @Throws(IOException::class)
        fun readByte(): Byte = readUnsignedByte().toByte()

        @Throws(IOException::class)
        fun readFully(dst: ByteArray) {
            var off = 0
            while (off < dst.size) {
                ensureBuffered()
                val inBuf = (pos - bufStart).toInt()
                val copy = minOf(dst.size - off, bufLen - inBuf)
                System.arraycopy(buf, inBuf, dst, off, copy)
                pos += copy
                off += copy
            }
        }

        @Throws(IOException::class)
        fun readIntBE(): Int {
            if (pos >= bufStart && pos <= fileLength - 4L && pos + 4L <= bufStart + bufLen) {
                val i = (pos - bufStart).toInt()
                pos += 4L
                return ((buf[i].toInt() and 0xFF) shl 24) or
                    ((buf[i + 1].toInt() and 0xFF) shl 16) or
                    ((buf[i + 2].toInt() and 0xFF) shl 8) or
                    (buf[i + 3].toInt() and 0xFF)
            }
            val b0 = readUnsignedByte()
            val b1 = readUnsignedByte()
            val b2 = readUnsignedByte()
            val b3 = readUnsignedByte()
            return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }

        @Throws(IOException::class)
        fun readShortLE(): Short {
            if (pos >= bufStart && pos <= fileLength - 2L && pos + 2L <= bufStart + bufLen) {
                val i = (pos - bufStart).toInt()
                pos += 2L
                return (((buf[i + 1].toInt() and 0xFF) shl 8) or
                    (buf[i].toInt() and 0xFF)).toShort()
            }
            val b0 = readUnsignedByte()
            val b1 = readUnsignedByte()
            return ((b1 shl 8) or b0).toShort()
        }

        @Throws(IOException::class)
        fun readUnsignedShortLE(): Int = readShortLE().toInt() and 0xFFFF

        @Throws(IOException::class)
        fun readU32LE(): Long {
            if (pos >= bufStart && pos <= fileLength - 4L && pos + 4L <= bufStart + bufLen) {
                val i = (pos - bufStart).toInt()
                pos += 4L
                return (buf[i].toLong() and 0xFFL) or
                    ((buf[i + 1].toLong() and 0xFFL) shl 8) or
                    ((buf[i + 2].toLong() and 0xFFL) shl 16) or
                    ((buf[i + 3].toLong() and 0xFFL) shl 24)
            }
            val b0 = readUnsignedByte().toLong()
            val b1 = readUnsignedByte().toLong()
            val b2 = readUnsignedByte().toLong()
            val b3 = readUnsignedByte().toLong()
            return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
        }

        @Throws(IOException::class)
        fun readU64LE(): Long {
            if (pos >= bufStart && pos <= fileLength - 8L && pos + 8L <= bufStart + bufLen) {
                val i = (pos - bufStart).toInt()
                pos += 8L
                return (buf[i].toLong() and 0xFFL) or
                    ((buf[i + 1].toLong() and 0xFFL) shl 8) or
                    ((buf[i + 2].toLong() and 0xFFL) shl 16) or
                    ((buf[i + 3].toLong() and 0xFFL) shl 24) or
                    ((buf[i + 4].toLong() and 0xFFL) shl 32) or
                    ((buf[i + 5].toLong() and 0xFFL) shl 40) or
                    ((buf[i + 6].toLong() and 0xFFL) shl 48) or
                    ((buf[i + 7].toLong() and 0xFFL) shl 56)
            }
            val lo = readU32LE()
            val hi = readU32LE()
            return lo or (hi shl 32)
        }
    }
}
