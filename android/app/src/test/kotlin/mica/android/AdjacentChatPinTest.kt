package mica.android

import org.junit.Assert.*
import org.junit.Test

class AdjacentChatPinTest {
    @Test fun movesToNeighborWithoutChangingAbsentSlot() {
        val order = listOf("a", "absent", "b", "c")
        val visible = setOf("a", "b", "c", "unpinned")
        assertEquals(listOf("b", "absent", "a", "c"), moveAdjacentChatPin(order, visible, "a", 1))
        assertEquals(listOf("b", "absent", "a", "c"), moveAdjacentChatPin(order, visible, "b", -1))
        assertEquals(listOf("a", "absent", "b", "c"), order)
    }

    @Test fun rejectsBoundsAbsentAndUnpinnedRows() {
        val order = listOf("a", "absent", "b")
        val visible = setOf("a", "b", "unpinned")
        assertNull(moveAdjacentChatPin(order, visible, "a", -1))
        assertNull(moveAdjacentChatPin(order, visible, "b", 1))
        assertNull(moveAdjacentChatPin(order, visible, "absent", 1))
        assertNull(moveAdjacentChatPin(order, visible, "unpinned", 1))
        assertNull(moveAdjacentChatPin(order, visible, "a", Int.MIN_VALUE))
    }
}
