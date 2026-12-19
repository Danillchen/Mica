package mica.android

import org.junit.Assert.*
import org.junit.Test

class PendingMediaAutoplayTest {
    @Test fun samePrivateRouteStillAllowsNormalAutoplay() {
        val request = PendingMediaAutoplay(setOf(7))
        request.onOutputsRemoved(setOf(8))
        assertTrue(request.canStart(setOf(7)))
    }

    @Test fun snapshotAloneStopsAutoplayWhenNoNoisyBroadcastIsSent() {
        val request = PendingMediaAutoplay(setOf(7))
        assertFalse(request.canStart(emptySet()))
        assertFalse(request.canStart(setOf(7))) // Reconnect is not another Play tap.
    }

    @Test fun delayedVideoSurfaceMustRecheckTheInitialOutputAtActualStart() {
        val request = PendingMediaAutoplay(setOf(7))
        assertTrue(request.canStart(setOf(7))) // Prepared; still waiting for the surface.
        assertFalse(request.canStart(setOf(8))) // The new route is not the initial one.
    }

    @Test fun callbackLossIsStickyEvenIfRouteReturnsBeforePreparationOrSurface() {
        val request = PendingMediaAutoplay(setOf(7, 8))
        request.onOutputsRemoved(setOf(8))
        assertFalse(request.canStart(setOf(7, 8)))
    }

    @Test fun initialSpeakerAndFreshExplicitPlayAreNotBlockedByAnOldAttempt() {
        val initialSpeaker = PendingMediaAutoplay(emptySet())
        initialSpeaker.onOutputsRemoved(setOf(7))
        assertTrue(initialSpeaker.canStart(emptySet()))
        val stale = PendingMediaAutoplay(setOf(7))
        stale.suppress()
        assertFalse(stale.canStart(setOf(7)))
        val explicit = PendingMediaAutoplay(emptySet())
        assertTrue(explicit.canStart(emptySet()))
    }
}
