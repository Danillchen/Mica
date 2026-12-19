package mica.android

import org.junit.Assert.*
import org.junit.Test

class TimelineMessageJumpTest {
    @Test fun repeatTapWithTheSameMessageDoesNotReusePreviousRequest() {
        val firstTap = TimelineMessageJump("chat", "42")
        val secondTap = TimelineMessageJump("chat", "42")
        assertTrue(secondTap.isCurrent(secondTap, "chat"))
        assertFalse(firstTap.isCurrent(secondTap, "chat"))
        assertFalse(secondTap.isCurrent(secondTap, "other-chat"))
        assertFalse(secondTap.isCurrent(null, "chat"))
    }

    @Test fun highlightMatchesOnlyTheExactLiveMessageInItsOwnChat() {
        val jump = TimelineMessageJump("a", "42")
        assertTrue(jump.marksRow("a", "42", removed = false))
        assertFalse(jump.marksRow("b", "42", removed = false))
        assertFalse(jump.marksRow("a", "41", removed = false))
        assertFalse(jump.marksRow("a", "42", removed = true))
    }

    @Test fun staleLayoutOrNeighborAtTheNewIndexDoesNotConfirmTheJump() {
        val jump = TimelineMessageJump("a", "42")
        assertTrue(jump.isVisible(4, "42", 4, 30, 70, 0, 400))
        assertFalse(jump.isVisible(4, "41", 4, 30, 70, 0, 400))
        assertFalse(jump.isVisible(4, "42", 3, 30, 70, 0, 400))
        assertFalse(jump.isVisible(-1, "42", 4, 30, 70, 0, 400))
    }

    @Test fun clippedTargetMustBeLegibleAndTallTargetsCanFillTheViewport() {
        val jump = TimelineMessageJump("a", "42")
        assertFalse(jump.isVisible(4, "42", 4, 390, 100, 0, 400))
        assertFalse(jump.isVisible(4, "42", 4, 420, 100, 0, 400))
        assertTrue(jump.isVisible(4, "42", 4, -600, 1000, 0, 400))
        assertFalse(jump.isVisible(4, "42", 4, 0, 100, 0, 0))
    }
}
