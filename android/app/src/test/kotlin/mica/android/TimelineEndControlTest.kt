package mica.android

import org.junit.Assert.*
import org.junit.Test

class TimelineEndControlTest {
    @Test fun oneTallMessageShowsTheControlWithoutChangingItemIndex() {
        assertTrue(shouldShowTimelineEndControl(true, firstVisibleIndex = 0, firstVisibleOffsetPx = 840, revealOffsetPx = 64))
        assertTrue(shouldShowTimelineEndControl(true, firstVisibleIndex = 0, firstVisibleOffsetPx = 64, revealOffsetPx = 64))
    }

    @Test fun shortHistoriesCanShowTheControlAfterTheNewestMessageLeavesView() {
        for (index in 1..2) assertTrue(shouldShowTimelineEndControl(
            true, firstVisibleIndex = index, firstVisibleOffsetPx = 0, revealOffsetPx = 64
        ))
    }

    @Test fun tinyDisplacementsAndAnAlreadyReachedEndStayUnobtrusive() {
        assertFalse(shouldShowTimelineEndControl(true, firstVisibleIndex = 0, firstVisibleOffsetPx = 63, revealOffsetPx = 64))
        assertFalse(shouldShowTimelineEndControl(false, firstVisibleIndex = 0, firstVisibleOffsetPx = 0, revealOffsetPx = 64))
        assertFalse(shouldShowTimelineEndControl(false, firstVisibleIndex = 3, firstVisibleOffsetPx = 840, revealOffsetPx = 64))
    }
}
