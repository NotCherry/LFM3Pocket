package com.notcherry.lfm3pocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #583 PR4: ROI crop geometry from Mirage boxes. */
class MirageRoiCropTest {

    @Test
    fun sanitizeSwapsClampsAndRejectsDegenerate() {
        assertEquals(
            MirageBox(0, 100, 300, 1000),
            MirageRoi.sanitize(MirageBox(300, 1200, -5, 100)),
        )
        assertNull(MirageRoi.sanitize(MirageBox(100, 100, 100, 300)))
        assertNull(MirageRoi.sanitize(MirageBox(100, 100, 300, 100)))
    }

    @Test
    fun unionCoversAllBoxesAndIgnoresDegenerate() {
        val union = MirageRoi.union(
            listOf(
                MirageBox(100, 200, 300, 260),
                MirageBox(50, 240, 500, 300),
                MirageBox(10, 10, 10, 10),
            ),
        )
        assertEquals(MirageBox(50, 200, 500, 300), union)
        assertNull(MirageRoi.union(emptyList()))
    }

    @Test
    fun paddingIsProportionalWithFloorAndClamp() {
        // 200x100 box at 8%: padX=16, padY floored to 12 permille.
        assertEquals(
            MirageBox(84, 88, 316, 212),
            MirageRoi.padded(MirageBox(100, 100, 300, 200)),
        )
        assertEquals(
            MirageBox(0, 0, 62, 62),
            MirageRoi.padded(MirageBox(0, 0, 50, 50)),
        )
        assertNull(MirageRoi.padded(MirageBox(0, 0, 50, 50), fraction = -1.0))
    }

    @Test
    fun pixelRectFloorsOriginCeilsFarEdge() {
        assertEquals(
            PixelRect(160, 120, 480, 360),
            MirageRoi.toPixelRect(MirageBox(250, 250, 750, 750), 640, 480),
        )
        assertEquals(
            PixelRect(0, 0, 2, 2),
            MirageRoi.toPixelRect(MirageBox(1, 1, 2, 2), 640, 640),
        )
        assertNull(MirageRoi.toPixelRect(MirageBox(0, 0, 10, 10), 0, 480))
    }

    @Test
    fun ensureMinSizeGrowsAroundCentreAndShiftsAtEdges() {
        assertEquals(
            PixelRect(220, 170, 420, 270),
            MirageRoi.ensureMinSize(PixelRect(300, 200, 340, 240), 640, 480, 200, 100),
        )
        assertEquals(
            PixelRect(0, 0, 200, 200),
            MirageRoi.ensureMinSize(PixelRect(0, 0, 40, 40), 640, 480, 200, 200),
        )
    }

    @Test
    fun detailBoxPrefersTextUnionThenDocumentObject() {
        val withText = MirageRecord(
            scene = null,
            objects = listOf(
                MirageObject(1, "paper", MirageBox(0, 0, 900, 900)),
            ),
            text = listOf(
                MirageTextLine(1, "Kup mleko", MirageBox(100, 100, 400, 160)),
                MirageTextLine(2, "12.05.2027", MirageBox(100, 180, 300, 240)),
            ),
            relations = emptyList(),
            form = null,
        )
        assertEquals(MirageBox(100, 100, 400, 240), MirageRoi.detailBox(withText))

        val documentOnly = withText.copy(
            text = emptyList(),
            objects = listOf(
                MirageObject(1, "mug", MirageBox(0, 0, 900, 900)),
                MirageObject(2, "poster", MirageBox(200, 100, 600, 500)),
                MirageObject(3, "sign", MirageBox(0, 0, 100, 100)),
            ),
        )
        assertEquals(MirageBox(200, 100, 600, 500), MirageRoi.detailBox(documentOnly))

        val nothing = documentOnly.copy(
            objects = listOf(MirageObject(1, "mug", MirageBox(0, 0, 100, 100))),
        )
        assertNull(MirageRoi.detailBox(nothing))
        assertNull(MirageRoi.detailRoi(nothing, 640, 480))
    }

    @Test
    fun cropCopiesExactRows() {
        val frame = RgbFrame(
            width = 4,
            height = 2,
            packedRgb = ByteArray(4 * 2 * 3) { it.toByte() },
        )
        val cropped = MirageRoi.crop(frame, PixelRect(1, 0, 3, 2))
        assertEquals(2, cropped.width)
        assertEquals(2, cropped.height)
        assertTrue(
            cropped.packedRgb.contentEquals(
                byteArrayOf(3, 4, 5, 6, 7, 8, 15, 16, 17, 18, 19, 20),
            ),
        )
    }

    @Test
    fun pixelRectEncodeDecodeRoundTrip() {
        val rect = PixelRect(10, 20, 300, 400)
        assertEquals(rect, PixelRect.decode(rect.encode()))
        assertNull(PixelRect.decode("10,20,300"))
        assertNull(PixelRect.decode("10,20,x,400"))
        assertNull(PixelRect.decode("300,20,10,400"))
        assertNull(PixelRect.decode(null))
    }
}
