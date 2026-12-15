package com.notcherry.lfm3pocket

import kotlin.math.roundToLong

/**
 * Pure size and orientation math for vision image preparation.
 * Kept free of Android framework types so JVM unit tests can cover it.
 */
object ImageGeometry {
    /** Matches `android.media.ExifInterface` orientation constants. */
    const val ORIENTATION_UNDEFINED = 0
    const val ORIENTATION_NORMAL = 1
    const val ORIENTATION_FLIP_HORIZONTAL = 2
    const val ORIENTATION_ROTATE_180 = 3
    const val ORIENTATION_FLIP_VERTICAL = 4
    const val ORIENTATION_TRANSPOSE = 5
    const val ORIENTATION_ROTATE_90 = 6
    const val ORIENTATION_TRANSVERSE = 7
    const val ORIENTATION_ROTATE_270 = 8

    class Size(@JvmField val width: Int, @JvmField val height: Int) {
        init {
            require(width >= 0 && height >= 0) { "Size must be non-negative" }
        }

        fun longestSide(): Int = maxOf(width, height)

        override fun equals(other: Any?): Boolean =
            this === other || (other is Size && width == other.width && height == other.height)

        override fun hashCode(): Int = 31 * width + height

        override fun toString(): String = "$width×$height"
    }

    /** True when EXIF orientation swaps width and height for display. */
    @JvmStatic
    fun swapsAxes(orientation: Int): Boolean =
        orientation == ORIENTATION_TRANSPOSE ||
            orientation == ORIENTATION_ROTATE_90 ||
            orientation == ORIENTATION_TRANSVERSE ||
            orientation == ORIENTATION_ROTATE_270

    @JvmStatic
    fun orientedSize(encodedWidth: Int, encodedHeight: Int, orientation: Int): Size {
        require(encodedWidth > 0 && encodedHeight > 0) { "Encoded size must be positive" }
        return if (swapsAxes(orientation)) Size(encodedHeight, encodedWidth) else Size(encodedWidth, encodedHeight)
    }

    /**
     * Target output size after optional longest-side downscale and optional center square crop.
     * [maxSide] of [Int.MAX_VALUE] means no downscale (Original).
     */
    @JvmStatic
    fun targetSize(orientedWidth: Int, orientedHeight: Int, maxSide: Int, cropToSquare: Boolean): Size {
        require(orientedWidth > 0 && orientedHeight > 0) { "Oriented size must be positive" }
        require(maxSide >= 1) { "maxSide must be at least 1" }

        var width = orientedWidth
        var height = orientedHeight
        val longest = maxOf(width, height)
        if (longest > maxSide) {
            val scale = maxSide.toDouble() / longest.toDouble()
            width = maxOf(1, (width * scale).roundToLong().toInt())
            height = maxOf(1, (height * scale).roundToLong().toInt())
        }
        return if (cropToSquare) {
            val side = minOf(width, height)
            Size(side, side)
        } else {
            Size(width, height)
        }
    }

    /**
     * Power-of-two `inSampleSize` so the decoded bitmap is at least as large as the target
     * on both axes (never undersamples below the needed pixels).
     */
    @JvmStatic
    fun sampleSize(sourceWidth: Int, sourceHeight: Int, targetWidth: Int, targetHeight: Int): Int {
        require(sourceWidth > 0 && sourceHeight > 0 && targetWidth > 0 && targetHeight > 0) {
            "Dimensions must be positive"
        }
        var sample = 1
        while (sourceWidth / (sample * 2) >= targetWidth && sourceHeight / (sample * 2) >= targetHeight) {
            sample *= 2
        }
        return sample
    }

    /** Center-crop rectangle in source bitmap coordinates. */
    @JvmStatic
    fun centerCropRect(sourceWidth: Int, sourceHeight: Int, targetWidth: Int, targetHeight: Int): IntArray {
        require(sourceWidth > 0 && sourceHeight > 0 && targetWidth > 0 && targetHeight > 0) {
            "Dimensions must be positive"
        }
        var width = minOf(sourceWidth, targetWidth)
        var height = minOf(sourceHeight, targetHeight)
        if (targetWidth == targetHeight) {
            val side = minOf(sourceWidth, sourceHeight)
            width = side
            height = side
        }
        val left = maxOf(0, (sourceWidth - width) / 2)
        val top = maxOf(0, (sourceHeight - height) / 2)
        return intArrayOf(left, top, width, height)
    }
}
