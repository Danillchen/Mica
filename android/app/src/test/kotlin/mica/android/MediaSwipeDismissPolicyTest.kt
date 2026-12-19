package mica.android

import org.junit.Assert.*
import org.junit.Test

class MediaSwipeDismissPolicyTest {
    private fun gesture() = MediaSwipeDismissPolicy(slop = 8f, distance = 96f)

    @Test fun smallTouchWaitsAndARealDownwardDragDismissesOnlyOnRelease() {
        val g = gesture()
        assertEquals(MediaSwipeDismissPolicy.Phase.Tracking, g.move(2f, 4f))
        assertEquals(MediaSwipeDismissPolicy.Phase.Downward, g.move(2f, 10f))
        assertEquals(MediaSwipeDismissPolicy.Phase.Downward, g.move(10f, 82f))
        assertTrue(g.release())
        assertFalse(g.release())
    }

    @Test fun horizontalAlbumDragInEitherDirectionCannotTurnIntoDismiss() {
        for (dx in listOf(-20f, 20f)) {
            val g = gesture()
            assertEquals(MediaSwipeDismissPolicy.Phase.Rejected, g.move(dx, 9f))
            assertEquals(MediaSwipeDismissPolicy.Phase.Rejected, g.move(0f, 160f))
            assertFalse(g.release())
        }
    }

    @Test fun upwardDragAndTapDoNotDismiss() {
        val up = gesture()
        assertEquals(MediaSwipeDismissPolicy.Phase.Rejected, up.move(0f, -22f))
        assertFalse(up.release(0f, 200f))
        assertFalse(gesture().release())
        assertFalse(gesture().release(0f, 100f))
    }

    @Test fun distanceIsNetOfReversalAndComparedToExactThreshold() {
        val g = gesture()
        g.move(0f, 110f)
        assertFalse(g.release(0f, -15f))

        val exact = gesture()
        exact.move(0f, 20f)
        assertTrue(exact.release(0f, 76f))
    }

    @Test fun horizontalTravelAfterLockCancelsTheFinalDownwardDominance() {
        val g = gesture()
        assertEquals(MediaSwipeDismissPolicy.Phase.Downward, g.move(2f, 15f))
        g.move(100f, 110f)
        assertFalse(g.release())
    }

    @Test fun cancelAlsoDisarmsAnAlreadyQualifiedDrag() {
        val g = gesture()
        g.move(0f, 120f)
        g.cancel() // second finger, competing gesture, disabled modifier, or Android cancellation
        assertEquals(MediaSwipeDismissPolicy.Phase.Rejected, g.phase)
        assertFalse(g.release())
    }
}
