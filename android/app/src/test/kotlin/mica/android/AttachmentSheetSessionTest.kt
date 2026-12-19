package mica.android

import org.junit.Assert.*
import org.junit.Test

class AttachmentSheetSessionTest {
    @Test fun rapidPickerTapCannotRepeatACompletedHandoff() {
        val sheet = AttachmentSheetSession()
        val calls = mutableListOf<String>()
        assertTrue(sheet.finish(visible = true) {
            calls.add("add photos")
            assertFalse(sheet.finish(visible = true) { calls.add("reentrant picker") })
        })
        assertFalse(sheet.finish(visible = true) { calls.add("second tap") })
        assertEquals(listOf("add photos"), calls)
    }

    @Test fun closedOrClosingSheetCannotHandOffAndNextOpeningCan() {
        val previous = AttachmentSheetSession()
        assertTrue(previous.finish(visible = true) {})
        assertFalse(previous.finish(visible = true) { fail("old close callback") })
        assertFalse(previous.finish(visible = false) { fail("closing sheet callback") })

        val next = AttachmentSheetSession()
        assertFalse(next.finish(visible = false) { fail("invisible sheet callback") })
        assertTrue(next.finish(visible = true) {})
    }

    @Test fun existingAttachmentChangesKeepOnlyEligiblePhotosInTapOrder() {
        val selected = listOf(9, 3, 5, 3, 4)
        assertEquals(listOf(9, 5), keepEligiblePhotos(selected, setOf(3), available = 2))
        assertEquals(listOf(9, 5, 4), keepEligiblePhotos(selected, setOf(3), available = 10))
        assertTrue(keepEligiblePhotos(selected, emptySet(), available = 0).isEmpty())
    }

    @Test fun anotherActivityCanReuseAnOpeningButAnotherConversationCannot() {
        val selected = mutableListOf("first photo", "other photo")
        val retained = AttachmentSheetOpening("original chat", selected)
        assertSame(selected, retained.forChat("original chat"))
        assertNull(retained.forChat("another chat"))
        assertNull(retained.forChat(null))
    }
}
