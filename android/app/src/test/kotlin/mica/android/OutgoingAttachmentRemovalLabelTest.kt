package mica.android

import org.junit.Assert.assertEquals
import org.junit.Test

class OutgoingAttachmentRemovalLabelTest {
    @Test fun singleAttachmentKeepsConciseRemovalAction() {
        assertEquals("Удалить вложение", outgoingAttachmentRemovalLabel(0, 1, "отчёт.pdf"))
    }

    @Test fun matchingNamesStillHaveDistinctActions() {
        assertEquals("Удалить вложение 1 из 2: отчёт.pdf", outgoingAttachmentRemovalLabel(0, 2, "отчёт.pdf"))
        assertEquals("Удалить вложение 2 из 2: отчёт.pdf", outgoingAttachmentRemovalLabel(1, 2, "отчёт.pdf"))
    }

    @Test fun missingNameStillAnnouncesThePosition() {
        assertEquals("Удалить вложение 2 из 3", outgoingAttachmentRemovalLabel(1, 3, "  "))
    }

    @Test fun longFileNameIsShortenedWithoutSplittingSupplementaryCharacters() {
        val visibleName = "a".repeat(63) + "📎"
        val file = " $visibleName остаток.pdf "
        assertEquals("Удалить вложение 1 из 2: $visibleName…", outgoingAttachmentRemovalLabel(0, 2, file))
    }
}
