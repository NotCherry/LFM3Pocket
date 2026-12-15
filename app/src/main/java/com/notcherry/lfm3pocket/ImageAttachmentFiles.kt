package com.notcherry.lfm3pocket

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/** Validates selected image files and creates bounded previews without decoding full-resolution photos. */
object ImageAttachmentFiles {
    private const val MAX_PREVIEW_DIMENSION = 640
    const val MAX_IMAGE_BYTES = 32L * 1024L * 1024L
    private const val MAX_IMAGE_DIMENSION = 8192
    private const val MAX_IMAGE_PIXELS = 40_000_000L

    @JvmStatic
    fun validationError(file: File?): String? {
        val fileError = validateFileSize(file)
        return if (fileError != null || file == null) {
            fileError ?: "Selected file is not a readable image."
        } else {
            val bounds = decodeBounds(file)
            validateBounds(bounds) ?: validatePreviewDecode(file)
        }
    }

    @JvmStatic
    fun decodePreview(file: File?): Bitmap? {
        if (validateFileSize(file) != null || file == null) return null
        val bounds = decodeBounds(file)
        return if (!hasValidBounds(bounds)) {
            null
        } else {
            val preview = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight)
            }
            BitmapFactory.decodeFile(file.absolutePath, preview)
        }
    }

    /**
     * Crash-safety probe: decode a tightly bounded bitmap before native mtmd sees the file.
     * Returns a user-facing error string, or null when the probe succeeds.
     * Does not write a downscaled inference copy (separate default-downscale work owns that).
     */
    @JvmStatic
    @Suppress("TooGenericExceptionCaught")
    fun boundedDecodeError(file: File?): String? {
        if (file == null || !file.isFile) return "Selected file is not a readable image."
        val bounds = try {
            decodeBounds(file)
        } catch (_: Throwable) {
            null
        }
        return when {
            bounds == null -> "Could not read this image safely on this phone."
            bounds.outWidth <= 0 || bounds.outHeight <= 0 -> "Selected file is not a readable image."
            else -> probeDecodeBitmap(file, computeSampleSize(bounds.outWidth, bounds.outHeight))
        }
    }

    private fun validateFileSize(file: File?): String? =
        when {
            file == null || !file.isFile || file.length() == 0L -> "Selected file is not a readable image."
            file.length() > MAX_IMAGE_BYTES -> "Selected image exceeds the 32 MiB limit."
            else -> null
        }

    private fun validateBounds(bounds: BitmapFactory.Options): String? =
        when {
            bounds.outWidth <= 0 || bounds.outHeight <= 0 -> "Selected file is not a readable image."
            bounds.outWidth.toLong() * bounds.outHeight > MAX_IMAGE_PIXELS ->
                "Image dimensions exceed the supported 40 megapixel limit."
            bounds.outWidth > MAX_IMAGE_DIMENSION || bounds.outHeight > MAX_IMAGE_DIMENSION ->
                "Image dimensions exceed the supported 8192 pixel limit."
            else -> null
        }

    private fun validatePreviewDecode(file: File): String? {
        val preview = decodePreview(file) ?: return "Selected file is not a readable image."
        preview.recycle()
        return null
    }

    private fun hasValidBounds(bounds: BitmapFactory.Options): Boolean {
        val positive = bounds.outWidth > 0 && bounds.outHeight > 0
        val withinPixels = bounds.outWidth.toLong() * bounds.outHeight <= MAX_IMAGE_PIXELS
        val withinDims = bounds.outWidth <= MAX_IMAGE_DIMENSION && bounds.outHeight <= MAX_IMAGE_DIMENSION
        return positive && withinPixels && withinDims
    }

    private fun decodeBounds(file: File): BitmapFactory.Options {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        return bounds
    }

    private fun computeSampleSize(width: Int, height: Int): Int {
        var sampleSize = 1
        while (width / sampleSize > MAX_PREVIEW_DIMENSION || height / sampleSize > MAX_PREVIEW_DIMENSION) {
            sampleSize *= 2
        }
        return sampleSize
    }

    @Suppress("TooGenericExceptionCaught")
    private fun probeDecodeBitmap(file: File, sampleSize: Int): String? {
        val probe = BitmapFactory.Options()
        probe.inSampleSize = sampleSize
        var bitmap: Bitmap? = null
        return try {
            bitmap = BitmapFactory.decodeFile(file.absolutePath, probe)
            if (bitmap == null) "Could not decode this image for on-device vision." else null
        } catch (_: OutOfMemoryError) {
            "This image is too large to decode safely on this phone. Try a smaller photo."
        } catch (_: Throwable) {
            "Could not decode this image for on-device vision."
        } finally {
            bitmap?.recycle()
        }
    }
}
