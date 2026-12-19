package mica.android

import mica.android.TimelineFollowAction.*
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineAutoFollowTest {
    @Test fun staysInsideTallNewestBubbleBeforeAndAfterNewRowsAreMeasured() {
        assertEquals(Stay, action(anchor = "previous", index = 0, offset = 840))
        assertEquals(Stay, action(anchor = "previous", index = 3, offset = 840))
        assertEquals(Stay, action(anchor = "previous", index = 0, offset = 64))
    }

    @Test fun followsNearBottomEvenIfAnArrivalBatchReindexedTheOldAnchor() {
        assertEquals(FollowArrival, action(anchor = "previous", index = 0))
        assertEquals(FollowArrival, action(anchor = "previous", index = 6, offset = 28))
        assertEquals(FollowArrival, action(anchor = "new", index = 0))
    }

    @Test fun leavesAnActiveScrollOrUnrelatedOrUnmeasuredAnchorAlone() {
        assertEquals(Stay, action(anchor = "previous", scrolling = true))
        assertEquals(Stay, action(anchor = "older", index = 1))
        assertEquals(Stay, action(anchor = null))
    }

    @Test fun onlyChangedNewestIsAnArrivalAndExplicitRequestsOverrideReaderPosition() {
        assertEquals(Stay, action(next = "previous", anchor = "previous"))
        assertEquals(Stay, action(previous = null, anchor = "new"))
        assertEquals(MoveToLatest, action(next = "previous", anchor = "older", index = 12,
            offset = 550, scrolling = true, explicit = true))
        assertEquals(MoveToLatest, action(anchor = null, explicit = true))
        assertEquals(Stay, action(next = null, explicit = true))
    }

    private fun action(
        previous: String? = "previous",
        next: String? = "new",
        anchor: String? = "previous",
        index: Int = 0,
        offset: Int = 0,
        scrolling: Boolean = false,
        explicit: Boolean = false
    ) = timelineFollowAction(previous, next, explicit, anchor, index, offset, scrolling, nearEndOffsetPx = 64)
}
