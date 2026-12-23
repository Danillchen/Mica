package mica.android

import org.junit.Assert.*
import org.junit.Test

class MessageMenuPlacementTest {
    private fun place(top: Int, bottom: Int, outgoing: Boolean = false) =
        placeMessageMenu(390, 800, 14, top, 365, bottom, outgoing, 280, 288, 8)

    @Test fun alignToBubbleAndPreferTheRoomierSide() {
        val top = place(30, 94)
        assertFalse(top.above)
        assertEquals(14, top.x)
        assertEquals(102, top.top(420))
        val bottom = place(690, 754, true)
        assertTrue(bottom.above)
        assertEquals(85, bottom.x)
        assertEquals(262, bottom.top(420))
    }

    @Test fun keepPictureVisibleInLandscape() {
        val beside = placeMessageMenu(820, 310, 420, 20, 800, 300, true, 280, 288, 8)
        assertEquals(132, beside.x)
        assertEquals(310, beside.availableHeight)
        assertEquals(0, beside.top(290))
    }

    @Test fun constrainVeryTallMessagesNarrowScreensAndClippedRows() {
        for (width in listOf(180, 320, 690)) for (height in listOf(140, 400, 900)) {
            for (top in listOf(-450, 0, 40, height - 12, height)) for (out in listOf(false, true)) {
                val p = placeMessageMenu(width, height, -10, top, width + 15, top + 580, out, 280, 288, 8)
                assertTrue(p.x >= 0 && p.x + p.width <= width)
                assertTrue(p.availableHeight in 1..height)
                val y = p.top(p.availableHeight)
                assertTrue(y >= 0 && y + p.availableHeight <= height)
            }
        }
    }

    @Test fun imageFollowsOnlyDownwardDragAndReturnsOnCancel() {
        val gesture = MediaSwipeDismissPolicy(8f, 96f)
        gesture.move(1f, 6f)
        assertEquals(0f, gesture.dragDistance, 0f)
        gesture.move(1f, 32f)
        assertEquals(30f, gesture.dragDistance, 0f)
        gesture.move(0f, -20f)
        assertEquals(10f, gesture.dragDistance, 0f)
        gesture.cancel()
        assertEquals(0f, gesture.dragDistance, 0f)
        assertFalse(gesture.release())
        assertEquals(0f, mediaDragFraction(100f, 0f), 0f)
        assertEquals(.5f, mediaDragFraction(200f, 800f), 0f)
        assertEquals(1f, mediaDragFraction(980f, 800f), 0f)
    }
}
