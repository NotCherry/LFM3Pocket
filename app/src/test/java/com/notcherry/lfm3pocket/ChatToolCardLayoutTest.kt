package com.notcherry.lfm3pocket

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The consent card pins risk/status/Approve/Reject outside its scroll; only
 * the details/result body shrinks on short screens. At 320x640 the chat panel
 * offers about 340dp and the resolved timer card measured 394dp, clipping its
 * status line out of the accessibility tree (deep E2E shard 2, 2026-12-19).
 */
class ChatToolCardLayoutTest {
    @Test
    fun shortPanelShrinksDetailsSoPinnedFooterFits() {
        // 340dp panel: 140dp of details leaves the 200dp pinned reserve.
        assertEquals(140.dp, toolCardDetailsCap(340.dp))
    }

    @Test
    fun tallPanelKeepsFullDetailsCap() {
        assertEquals(220.dp, toolCardDetailsCap(640.dp))
        assertEquals(220.dp, toolCardDetailsCap(Dp.Infinity))
    }

    @Test
    fun tinyPanelKeepsReadableDetailsFloor() {
        assertEquals(96.dp, toolCardDetailsCap(240.dp))
    }
}
