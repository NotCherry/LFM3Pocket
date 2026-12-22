package com.notcherry.lfm3pocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Downscales / optionally crops images for the mtmd projector path without mutating the
 * caller's original file. Decodes with `inSampleSize` (and ImageDecoder target size
 * on API 28+) so full-resolution bitmaps are never allocated for large phone photos.
 */
object ImagePreprocessor {
    class Result internal constructor(
        @JvmField val file: File,
        @JvmField val width: Int,
        @JvmField val height: Int,
        @JvmField val prepared: Boolean,
    ) {
        @JvmField
        val caption: String = if (prepared) {
            "Prepared " + width + "×" + height
        } else {
            "Original " + width + "×" + height
        }
    }

    /**
     * Prepares [source] for vision inference into a new cache file.
     * The source file is never overwritten.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun prepare(context: Context?, source: File?, settings: ImageSettings?): Result {
        if (context == null || source == null || settings == null) {
            throw IllegalArgumentException("Missing preprocessor input")
        }
        if (!source.isFile || source.length() == 0L) {
            throw IOException("Selected file is not a readable image.")
        }

        val bounds = readBounds(source)
        val orientation = readOrientation(source)
        val oriented = ImageGeometry.orientedSize(bounds.width, bounds.height, orientation)
        val orientationChange = orientation != ExifInterface.ORIENTATION_NORMAL &&
            orientation != ExifInterface.ORIENTATION_UNDEFINED &&
            orientation != 0

        // Pass through only when preparation is off, or Original+no-crop with upright EXIF.
        // Otherwise write a new JPEG so mtmd sees upright pixels without touching the source file.
        if (!settings.enabled || (!settings.needsReencode() && !orientationChange)) {
            return Result(source, oriented.width, oriented.height, false)
        }

        val target = ImageGeometry.targetSize(
            oriented.width,
            oriented.height,
            if (settings.enabled) settings.maxSidePixels() else Int.MAX_VALUE,
            settings.enabled && settings.cropToSquare,
        )
        val decoded = decodeSampled(source, bounds, oriented, target, orientation)
            ?: throw IOException("Selected file is not a readable image.")

        val orientedBitmap =
            if (shouldApplyExifTransform(decoded.alreadyOriented)) {
                applyOrientation(decoded.bitmap, orientation)
            } else {
                decoded.bitmap
            }
        if (orientedBitmap !== decoded.bitmap) decoded.bitmap.recycle()

        val output = scaleAndCrop(orientedBitmap, target, settings.cropToSquare)
        if (output !== orientedBitmap) orientedBitmap.recycle()

        val outWidth = output.width
        val outHeight = output.height
        val prepared = File(context.cacheDir, visionFileName(source.name))
        try {
            writeJpeg(output, prepared, settings.jpegQuality)
        } finally {
            output.recycle()
        }
        if (!prepared.isFile || prepared.length() == 0L) {
            prepared.delete()
            throw IOException("Could not write the prepared image.")
        }
        return Result(prepared, outWidth, outHeight, true)
    }

    private fun visionFileName(sourceName: String?): String {
        var base = sourceName ?: "photo"
        val dot = base.lastIndexOf('.')
        if (dot > 0) base = base.substring(0, dot)
        if (base.startsWith("camera-") || base.startsWith("photo-")) {
            return base + "-vision.jpg"
        }
        return "photo-" + System.currentTimeMillis() + "-vision.jpg"
    }

    private class Bounds(val width: Int, val height: Int)

    private class DecodedImage(val bitmap: Bitmap, val alreadyOriented: Boolean)

    internal fun shouldApplyExifTransform(decodedByImageDecoder: Boolean): Boolean = !decodedByImageDecoder

    @Throws(IOException::class)
    private fun readBounds(source: File): Bounds {
        val options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        BitmapFactory.decodeFile(source.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) {
            throw IOException("Selected file is not a readable image.")
        }
        return Bounds(options.outWidth, options.outHeight)
    }

    private fun readOrientation(source: File): Int {
        try {
            FileInputStream(source).use { input ->
                val exif = ExifInterface(input)
                return exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }
        } catch (_: IOException) {
            return ExifInterface.ORIENTATION_NORMAL
        }
    }

    @Throws(IOException::class)
    private fun decodeSampled(
        source: File,
        bounds: Bounds,
        oriented: ImageGeometry.Size,
        target: ImageGeometry.Size,
        orientation: Int,
    ): DecodedImage? {
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                // ImageDecoder auto-applies EXIF orientation to both info.size and the output Bitmap.
                val decoderW = maxOf(target.width, minOf(oriented.width, target.width * 2))
                val decoderH = maxOf(target.height, minOf(oriented.height, target.height * 2))
                val decoderSource = ImageDecoder.createSource(source)
                val bitmap = ImageDecoder.decodeBitmap(decoderSource) { decoder, info, _ ->
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                    val size: Size = info.size
                    val sample = ImageGeometry.sampleSize(size.width, size.height, decoderW, decoderH)
                    val outW = maxOf(1, size.width / sample)
                    val outH = maxOf(1, size.height / sample)
                    decoder.setTargetSize(outW, outH)
                }
                return DecodedImage(bitmap, alreadyOriented = true)
            } catch (_: IOException) {
                // Fall through to BitmapFactory.
            }
        }

        // BitmapFactory decodes against the pre-rotation pixel grid, so swap target axes when EXIF rotates 90/270.
        var decodeTargetW = target.width
        var decodeTargetH = target.height
        if (ImageGeometry.swapsAxes(orientation)) {
            decodeTargetW = target.height
            decodeTargetH = target.width
        }
        // Prefer a little headroom so createScaledBitmap quality stays good.
        decodeTargetW = maxOf(decodeTargetW, minOf(bounds.width, decodeTargetW * 2))
        decodeTargetH = maxOf(decodeTargetH, minOf(bounds.height, decodeTargetH * 2))

        val sample = ImageGeometry.sampleSize(bounds.width, bounds.height, decodeTargetW, decodeTargetH)
        val options = BitmapFactory.Options()
        options.inSampleSize = sample
        options.inPreferredConfig = Bitmap.Config.ARGB_8888
        val bitmap = BitmapFactory.decodeFile(source.absolutePath, options)
            ?: throw IOException("Selected file is not a readable image.")
        return DecodedImage(bitmap, alreadyOriented = false)
    }

    private fun applyOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            // ORIENTATION_NORMAL, ORIENTATION_UNDEFINED, and unknown values keep the source.
            else -> return source
        }
        val transformed = Bitmap.createBitmap(
            source,
            0,
            0,
            source.width,
            source.height,
            matrix,
            true,
        )
        return transformed ?: source
    }

    @Suppress("ReturnCount") // Mechanical conversion; preserves Java control flow.
    private fun scaleAndCrop(source: Bitmap, target: ImageGeometry.Size, cropToSquare: Boolean): Bitmap {
        if (cropToSquare) {
            val rect = ImageGeometry.centerCropRect(
                source.width,
                source.height,
                target.width,
                target.height,
            )
            val cropped = Bitmap.createBitmap(source, rect[0], rect[1], rect[2], rect[3])
            if (cropped.width == target.width && cropped.height == target.height) return cropped
            val scaled = Bitmap.createScaledBitmap(cropped, target.width, target.height, true)
            if (scaled !== cropped) cropped.recycle()
            return scaled
        }
        if (source.width == target.width && source.height == target.height) return source
        return Bitmap.createScaledBitmap(source, target.width, target.height, true)
    }

    @Throws(IOException::class)
    private fun writeJpeg(bitmap: Bitmap, destination: File, quality: Int) {
        val partial = File(destination.absolutePath + ".partial")
        FileOutputStream(partial).use { output ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                throw IOException("JPEG compression failed.")
            }
            output.fd.sync()
        }
        if (destination.exists() && !destination.delete()) {
            partial.delete()
            throw IOException("Could not replace the prepared image.")
        }
        if (!partial.renameTo(destination)) {
            partial.delete()
            throw IOException("Could not finalize the prepared image.")
        }
    }
}
