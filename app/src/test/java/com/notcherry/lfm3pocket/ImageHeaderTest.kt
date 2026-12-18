package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class ImageHeaderTest {
    private fun tempFile(bytes: ByteArray): File {
        val file = File.createTempFile("header", ".bin")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    /** Minimal JPEG: SOI, APP0, SOF0 with the given dimensions, EOI. */
    private fun jpegHeader(width: Int, height: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
        'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0,
        1, 1, 0, 0, 1, 0, 1, 0, 0,
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08,
        (height shr 8).toByte(), height.toByte(),
        (width shr 8).toByte(), width.toByte(),
        0x03, 0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
        0xFF.toByte(), 0xD9.toByte(),
    )

    @Test
    fun parsesJpegDimensions() {
        val file = tempFile(jpegHeader(640, 480))
        assertEquals(ImageHeader.Dimensions(640, 480), ImageHeader.dimensions(file))
    }

    @Test
    fun parsesPngDimensions() {
        val png = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13,
            'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(),
            0, 0, 0x04, 0x00, 0, 0, 0x03, 0x00,
        )
        assertEquals(ImageHeader.Dimensions(1024, 768), ImageHeader.dimensions(tempFile(png)))
    }

    @Test
    fun rejectsNonImagesAndTruncatedFiles() {
        assertNull(ImageHeader.dimensions(tempFile("not an image at all........".toByteArray())))
        assertNull(ImageHeader.dimensions(tempFile(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))))
        assertNull(ImageHeader.dimensions(null))
        assertNull(ImageHeader.dimensions(File("/nonexistent/photo.jpg")))
    }

    @Test
    fun validationAcceptsHeaderValidImageWithoutBitmapFactory() {
        val file = tempFile(jpegHeader(1, 1))
        assertNull(ImageAttachmentFiles.validationError(file))
        assertNull(ImageAttachmentFiles.boundedDecodeError(file))
    }

    @Test
    fun validationRejectsOversizedHeaderDimensions() {
        val file = tempFile(jpegHeader(9000, 9000))
        assertEquals(
            "Image dimensions exceed the supported 40 megapixel limit.",
            ImageAttachmentFiles.validationError(file),
        )
    }
}
