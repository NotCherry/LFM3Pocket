package com.notcherry.lfm3pocket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Renders PDF pages on-device using Android's built-in [PdfRenderer] into bounded JPEG
 * cache files so scanned/image-only PDFs (or user-selected vision PDFs) can be fed directly
 * into the multimodal projector without external native dependencies.
 */
object PdfPageRenderer {
    const val MAX_VISION_PAGES = 4
    private const val DEFAULT_MAX_SIDE = 1024
    private const val MIN_RENDER_SIDE = 256
    private const val MAX_RENDER_SIDE = 1536

    class RenderedPage(
        @JvmField val file: File,
        @JvmField val pageNumber: Int,
        @JvmField val totalPages: Int,
        @JvmField val width: Int,
        @JvmField val height: Int,
        displayName: String?,
    ) {
        @JvmField val label: String

        @JvmField val caption: String

        init {
            val base = displayName?.trim { it <= ' ' }?.takeIf { it.isNotEmpty() } ?: "document.pdf"
            label = if (totalPages > 1) "$base · p.$pageNumber" else base
            caption = "Page $pageNumber/$totalPages · ${width}×$height"
        }
    }

    class Result private constructor(
        pages: List<RenderedPage>?,
        @JvmField val totalPages: Int,
        @JvmField val truncated: Boolean,
        @JvmField val error: String?,
    ) {
        @JvmField val pages: List<RenderedPage> =
            if (pages == null) emptyList() else Collections.unmodifiableList(pages)

        fun isOk(): Boolean = error == null && pages.isNotEmpty()

        companion object {
            @JvmStatic
            fun ok(pages: List<RenderedPage>, totalPages: Int, truncated: Boolean): Result =
                Result(pages, totalPages, truncated, null)

            @JvmStatic
            fun error(error: String): Result = Result(emptyList(), 0, false, error)
        }
    }

    /** Computes bounded pixel dimensions preserving aspect ratio for a PDF page in points. */
    @JvmStatic
    fun computeRenderSize(pageWidthPt: Int, pageHeightPt: Int, maxSidePx: Int): ImageGeometry.Size {
        val safeW = maxOf(1, pageWidthPt)
        val safeH = maxOf(1, pageHeightPt)
        val bound = maxOf(
            MIN_RENDER_SIDE,
            minOf(MAX_RENDER_SIDE, if (maxSidePx > 0) maxSidePx else DEFAULT_MAX_SIDE),
        )
        return if (safeW >= safeH) {
            ImageGeometry.Size(bound, maxOf(1, (safeH.toFloat() * bound / safeW).roundToInt()))
        } else {
            ImageGeometry.Size(maxOf(1, (safeW.toFloat() * bound / safeH).roundToInt()), bound)
        }
    }

    @JvmStatic
    @Suppress("LongMethod", "ReturnCount") // Mechanical conversion; preserves Java control flow.
    fun renderPages(
        context: Context?,
        pdfFile: File?,
        displayName: String?,
        settings: ImageSettings?,
        maxPages: Int,
        cancelled: AtomicBoolean?,
    ): Result {
        if (context == null || pdfFile == null || !pdfFile.isFile) {
            return Result.error("Could not read this PDF file.")
        }
        val limit = maxOf(1, minOf(MAX_VISION_PAGES, if (maxPages > 0) maxPages else MAX_VISION_PAGES))
        val targetMaxSide = if (settings != null && settings.enabled) {
            minOf(MAX_RENDER_SIDE, maxOf(512, settings.maxSidePixels()))
        } else {
            DEFAULT_MAX_SIDE
        }
        val jpegQuality = if (settings != null) maxOf(60, minOf(95, settings.jpegQuality)) else 85
        val rendered = ArrayList<RenderedPage>()
        val stamp = System.currentTimeMillis()
        try {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val total = renderer.pageCount
                    if (total <= 0) {
                        return Result.error("This PDF has no readable pages.")
                    }
                    val count = minOf(total, limit)
                    for (i in 0 until count) {
                        if (cancelled?.get() == true) {
                            cleanupFiles(rendered)
                            return Result.error("PDF import cancelled.")
                        }
                        var bitmap: Bitmap? = null
                        try {
                            renderer.openPage(i).use { page ->
                                val size = computeRenderSize(page.width, page.height, targetMaxSide)
                                val bmp = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                                bitmap = bmp
                                // PDF pages have transparent backgrounds by default; fill white so black text stays readable.
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val out = File(context.cacheDir, "pdf-page-$stamp-${i + 1}.jpg")
                                writeJpeg(bmp, out, jpegQuality)
                                rendered.add(
                                    RenderedPage(out, i + 1, total, size.width, size.height, displayName),
                                )
                            }
                        } finally {
                            bitmap?.takeIf { !it.isRecycled }?.recycle()
                        }
                    }
                    return Result.ok(rendered, total, total > count)
                }
            }
        } catch (e: SecurityException) {
            cleanupFiles(rendered)
            return Result.error("This PDF is password-protected and cannot be rendered.")
        } catch (e: IOException) {
            cleanupFiles(rendered)
            return Result.error("Could not render this PDF as images.")
        } catch (e: IllegalArgumentException) {
            cleanupFiles(rendered)
            return Result.error("Could not render this PDF as images.")
        } catch (e: OutOfMemoryError) {
            cleanupFiles(rendered)
            return Result.error("This PDF is too large to render on this phone.")
        }
    }

    @Throws(IOException::class)
    private fun writeJpeg(bitmap: Bitmap, target: File, quality: Int) {
        try {
            FileOutputStream(target).use { fos ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, fos)) {
                    throw IOException("Could not encode rendered PDF page.")
                }
                fos.fd.sync()
            }
        } catch (e: IOException) {
            target.delete()
            throw e
        }
    }

    private fun cleanupFiles(pages: List<RenderedPage>) {
        for (page in pages) {
            if (page.file.exists()) {
                page.file.delete()
            }
        }
    }
}
