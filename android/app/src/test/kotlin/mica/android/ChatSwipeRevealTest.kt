package mica.android

import org.junit.Assert.*
import org.junit.Test

class ChatSwipeRevealTest {
    @Test fun startwardSwipeExposesEndActionInBothDirections() {
        val ltr = ChatSwipeReveal(width = 100f, rightToLeft = false)
        val rtl = ChatSwipeReveal(width = 100f, rightToLeft = true)
        assertEquals(80f, ltr.drag(0f, -80f), 0f)
        assertEquals(80f, rtl.drag(0f, 80f), 0f)
        assertEquals(-80f, ltr.shift(80f), 0f)
        assertEquals(80f, rtl.shift(80f), 0f)
        assertEquals(0f, rtl.drag(0f, -80f), 0f)
        assertEquals(0f, ltr.drag(0f, 80f), 0f)
    }

    @Test fun dragCanRetractOrReachLimitAndActivatesOnlyAtThreshold() {
        val rtl = ChatSwipeReveal(100f, rightToLeft = true)
        assertEquals(100f, rtl.drag(90f, 30f), 0f)
        assertEquals(50f, rtl.drag(90f, -40f), 0f)
        assertEquals(0f, rtl.drag(90f, -120f), 0f)
        assertFalse(rtl.shouldActivate(77f))
        assertTrue(rtl.shouldActivate(78f))
        assertFalse(ChatSwipeReveal(0f, rightToLeft = false).shouldActivate(0f))
    }
}
