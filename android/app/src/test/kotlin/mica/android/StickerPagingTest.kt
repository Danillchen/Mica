package mica.android

import org.junit.Assert.*
import org.junit.Test

class StickerPagingTest {
    @Test fun failedMiddleStickerSliceIsRetriedExactlyWithoutSkipping() {
        val ids = (1L..300L).toList()
        val cursor = StickerPageCursor(100)
        val first = checkNotNull(cursor.begin(ids))
        assertEquals((1L..100L).toList(), first.ids)
        assertTrue(cursor.complete(first))

        val middle = checkNotNull(cursor.begin(ids))
        assertEquals((101L..200L).toList(), middle.ids)
        assertNull(cursor.begin(ids))
        assertTrue(cursor.fail(middle))
        assertEquals(100, cursor.acceptedCount)

        val retry = checkNotNull(cursor.begin(ids))
        assertEquals(middle.ids, retry.ids)
        assertFalse(cursor.complete(middle))
        assertTrue(cursor.complete(retry))
        val last = checkNotNull(cursor.begin(ids))
        assertEquals((201L..300L).toList(), last.ids)
        assertTrue(cursor.complete(last))
        assertFalse(cursor.hasMore(ids))
    }

    @Test fun shortPackSliceAdvancesOnlyItsActualLengthBeforeNewMarkerArrives() {
        val cursor = StickerPageCursor(40)
        val initial = (1L..45L).toList()
        assertTrue(cursor.complete(checkNotNull(cursor.begin(initial))))
        val short = checkNotNull(cursor.begin(initial))
        assertEquals((41L..45L).toList(), short.ids)
        assertTrue(cursor.complete(short))
        assertEquals(45, cursor.acceptedCount)
        assertFalse(cursor.hasMore(initial))

        val expanded = (1L..145L).toList()
        assertEquals((46L..85L).toList(), cursor.begin(expanded)?.ids)
    }

    @Test fun successfulShortAssetResponseStillConsumesTheAddressedSlice() {
        val cursor = StickerPageCursor(40)
        val ids = (1L..80L).toList()
        val first = checkNotNull(cursor.begin(ids))
        val simulatedResponse = first.ids.take(2)
        assertTrue(simulatedResponse.size < first.ids.size)
        assertTrue(cursor.complete(first))
        assertEquals(40, cursor.acceptedCount)
        assertEquals((41L..80L).toList(), cursor.begin(ids)?.ids)
    }

    @Test fun reopeningSamePackRejectsOldInFlightSuccessOrFailure() {
        val cursor = StickerPageCursor(100)
        val packA = (1L..150L).toList()
        val oldA = checkNotNull(cursor.begin(packA))
        cursor.reset()
        val oldB = checkNotNull(cursor.begin((101L..250L).toList()))
        cursor.reset()
        val newA = checkNotNull(cursor.begin(packA))
        assertEquals(oldA.ids, newA.ids)
        assertFalse(cursor.complete(oldA))
        assertFalse(cursor.fail(oldB))
        assertTrue(cursor.complete(newA))
    }

    @Test fun failedStickerLaneCannotAdvanceOrMaskIndependentPackLane() {
        val ids = (1L..150L).toList()
        val packs = StickerPageCursor(40)
        val stickers = StickerPageCursor(100)
        val pack = checkNotNull(packs.begin(ids))
        val sticker = checkNotNull(stickers.begin(ids))
        assertTrue(stickers.fail(sticker))
        assertTrue(packs.complete(pack))
        assertEquals(40, packs.acceptedCount)
        assertEquals(0, stickers.acceptedCount)
        assertEquals(sticker.ids, stickers.begin(ids)?.ids)
    }

    @Test fun markerCyclesAndExhaustionTerminateTheChain() {
        val cycles = StickerPackMarkers()
        assertEquals(2L, cycles.afterPage(1, 2))
        assertNull(cycles.afterPage(2, 1))
        assertNull(StickerPackMarkers().afterPage(1, 1))

        val bounded = StickerPackMarkers(maxPages = 2)
        assertEquals(2L, bounded.afterPage(1, 2))
        assertNull(bounded.afterPage(2, 3))
    }
}
