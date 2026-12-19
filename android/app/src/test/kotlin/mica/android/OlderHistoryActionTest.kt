package mica.android

import org.junit.Assert.*
import org.junit.Test

class OlderHistoryActionTest {
    @Test fun shortIdleHistoryWithItsOldestMessageMeasuredCanBeLoadedExplicitly() {
        val next = nextOlderHistoryBoundary(true, oldestId = "10", requestedId = null, awaitingAcknowledgment = false)
        assertTrue(shouldShowOlderHistoryAction(next, "10", canScrollOlder = false, scrolling = false))
    }

    @Test fun staleOrUnmeasuredLayoutAndMovingViewportCannotOfferTheButton() {
        assertFalse(shouldShowOlderHistoryAction("10", null, canScrollOlder = false, scrolling = false))
        assertFalse(shouldShowOlderHistoryAction("10", "9", canScrollOlder = false, scrolling = false))
        assertFalse(shouldShowOlderHistoryAction("10", "10", canScrollOlder = true, scrolling = false))
        assertFalse(shouldShowOlderHistoryAction("10", "10", canScrollOlder = false, scrolling = true))
    }

    @Test fun loadingRetryOrExhaustionDisableTheOrdinaryAction() {
        val noRequest = nextOlderHistoryBoundary(false, oldestId = "10", requestedId = null, awaitingAcknowledgment = false)
        assertNull(noRequest)
        assertFalse(shouldShowOlderHistoryAction(noRequest, "10", canScrollOlder = false, scrolling = false))
        assertNull(nextOlderHistoryBoundary(true, oldestId = null, requestedId = null, awaitingAcknowledgment = false))
    }

    @Test fun rapidManualAndAutomaticRequestsCannotOverlap() {
        val requested = nextOlderHistoryBoundary(true, oldestId = "10", requestedId = null, awaitingAcknowledgment = false)
        assertEquals("10", requested)
        assertNull(nextOlderHistoryBoundary(true, oldestId = "10", requestedId = requested, awaitingAcknowledgment = true))
        assertNull(nextOlderHistoryBoundary(true, oldestId = "10", requestedId = requested,
            awaitingAcknowledgment = true, explicit = true))
        assertNull(nextOlderHistoryBoundary(true, oldestId = "9", requestedId = requested, awaitingAcknowledgment = true))
    }

    @Test fun declinedRequestNeverLoopsAutomaticallyButAllowsAnExplicitRetryAfterTheGuardReleases() {
        assertNull(nextOlderHistoryBoundary(true, oldestId = "10", requestedId = "10", awaitingAcknowledgment = false))
        assertEquals("10", nextOlderHistoryBoundary(true, oldestId = "10", requestedId = "10",
            awaitingAcknowledgment = false, explicit = true))
        assertEquals("9", nextOlderHistoryBoundary(true, oldestId = "9", requestedId = "10", awaitingAcknowledgment = false))
    }
}
