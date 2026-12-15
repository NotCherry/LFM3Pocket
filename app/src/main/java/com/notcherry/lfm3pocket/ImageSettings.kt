package com.notcherry.lfm3pocket

import java.util.Collections

/**
 * Vision image preparation preferences.
 *
 * Default max side is 512 to match `clip.vision.image_size` on LFM3 mmproj GGUFs.
 * LFM3-VL uses native-resolution / dynamic pixel budgets (not fixed 512 tiles), so square
 * crop stays off by default to preserve aspect ratio for the projector.
 */
class ImageSettings(
    @JvmField val enabled: Boolean,
    maxSide: MaxSide?,
    @JvmField val cropToSquare: Boolean,
    @JvmField val jpegQuality: Int,
) {
    enum class MaxSide(@JvmField val pixels: Int, @JvmField val label: String) {
        SIDE_384(384, "384"),
        SIDE_512(512, "512"),
        SIDE_768(768, "768"),
        SIDE_1024(1024, "1024"),
        ORIGINAL(Int.MAX_VALUE, "Original"),
        ;

        companion object {
            @JvmStatic
            fun fromPixels(pixels: Int): MaxSide {
                for (side in entries) {
                    if (side.pixels == pixels) return side
                }
                throw IllegalArgumentException("Unsupported max image size: $pixels")
            }

            @JvmStatic
            fun fromLabel(label: String?): MaxSide {
                for (side in entries) {
                    if (side.label == label) return side
                }
                throw IllegalArgumentException("Unsupported max image size label: $label")
            }
        }
    }

    @JvmField
    val maxSide: MaxSide

    init {
        if (maxSide == null) throw IllegalArgumentException("Max side is required")
        if (jpegQuality < 40 || jpegQuality > 95) {
            throw IllegalArgumentException("JPEG quality must be 40–95")
        }
        this.maxSide = maxSide
    }

    fun needsReencode(): Boolean = enabled && (maxSide != MaxSide.ORIGINAL || cropToSquare)

    fun maxSidePixels(): Int = maxSide.pixels

    fun summary(): String {
        if (!enabled) return "Images · preparation off"
        val crop = if (cropToSquare) " · square crop" else ""
        if (maxSide == MaxSide.ORIGINAL && !cropToSquare) {
            return "Images · Original · JPEG $jpegQuality"
        }
        return "Images · max " + maxSide.label + crop + " · JPEG " + jpegQuality
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ImageSettings) return false
        return enabled == other.enabled &&
            cropToSquare == other.cropToSquare &&
            jpegQuality == other.jpegQuality &&
            maxSide == other.maxSide
    }

    override fun hashCode(): Int {
        var result = enabled.hashCode()
        result = 31 * result + maxSide.hashCode()
        result = 31 * result + cropToSquare.hashCode()
        result = 31 * result + jpegQuality
        return result
    }

    /** Serializable map for persistence unit tests and DataStore adapters. */
    fun toPersistenceMap(): Map<String, Any> {
        val map = LinkedHashMap<String, Any>()
        map[KEY_ENABLED] = enabled
        map[KEY_MAX_SIDE] = maxSide.pixels
        map[KEY_CROP_SQUARE] = cropToSquare
        map[KEY_JPEG_QUALITY] = jpegQuality
        return Collections.unmodifiableMap(map)
    }

    companion object {
        const val KEY_MAX_SIDE = "image_max_side"
        const val KEY_CROP_SQUARE = "image_crop_square"
        const val KEY_JPEG_QUALITY = "image_jpeg_quality"
        const val KEY_ENABLED = "image_preprocess_enabled"

        /** On by default: downscale to the projector's nominal 512 px longest side. */
        @JvmField
        val DEFAULT = ImageSettings(true, MaxSide.SIDE_512, false, 85)

        @JvmStatic
        fun fromPersistenceMap(map: Map<String, *>?): ImageSettings {
            if (map.isNullOrEmpty()) return DEFAULT
            val enabled = readBoolean(map[KEY_ENABLED], DEFAULT.enabled)
            val maxPixels = readInt(map[KEY_MAX_SIDE], DEFAULT.maxSide.pixels)
            val crop = readBoolean(map[KEY_CROP_SQUARE], DEFAULT.cropToSquare)
            val quality = readInt(map[KEY_JPEG_QUALITY], DEFAULT.jpegQuality)
            return try {
                ImageSettings(enabled, MaxSide.fromPixels(maxPixels), crop, quality)
            } catch (invalid: IllegalArgumentException) {
                DEFAULT
            }
        }

        private fun readBoolean(value: Any?, fallback: Boolean): Boolean =
            if (value is Boolean) value else fallback

        private fun readInt(value: Any?, fallback: Int): Int = when (value) {
            is Int -> value
            is Number -> value.toInt()
            else -> fallback
        }
    }
}
