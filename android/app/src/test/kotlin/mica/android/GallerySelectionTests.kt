package mica.android

import org.junit.Assert.*
import org.junit.Test

class GallerySelectionTests {
    @Test
    fun maintainsSelectionOrderAndRenumbersAfterRemoval() {
        var selection = emptyList<Long>()
        for (id in listOf(8L, 3L, 5L)) selection = toggleAttachmentSelection(selection, id, 10)
        assertEquals(listOf(8L, 3L, 5L), selection)
        selection = toggleAttachmentSelection(selection, 3L, 10)
        assertEquals(listOf(8L, 5L), selection)
        selection = toggleAttachmentSelection(selection, 3L, 10)
        assertEquals(listOf(8L, 5L, 3L), selection)
    }

    @Test
    fun limitsSelectionByExistingAttachmentsAndStillAllowsRemoval() {
        val slots = attachmentSlots(8, replacing = false)
        assertEquals(2, slots)
        val selected = listOf(6, 7)
        assertEquals(selected, toggleAttachmentSelection(selected, 8, slots))
        assertEquals(listOf(7), toggleAttachmentSelection(selected, 6, slots))
        assertEquals(emptyList<Int>(), toggleAttachmentSelection(emptyList(), 1, attachmentSlots(10, false)))
    }

    @Test
    fun detectsCategoryChangeWithoutReducingReplacementSlots() {
        val photos = List(10) { OutgoingAttachmentType.Photo }
        assertTrue(requiresAttachmentReplacement(photos, OutgoingAttachmentType.File))
        assertFalse(requiresAttachmentReplacement(photos, OutgoingAttachmentType.Photo))
        assertFalse(requiresAttachmentReplacement(emptyList(), OutgoingAttachmentType.File))
        assertEquals(10, attachmentSlots(photos.size, replacing = true))
    }
}
