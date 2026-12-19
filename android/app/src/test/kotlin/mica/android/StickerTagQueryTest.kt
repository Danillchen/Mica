package mica.android

import org.junit.Assert.*
import org.junit.Test

class StickerTagQueryTest {
    @Test fun textAndEmojiPresentationSelectorsAreEquivalentInEitherDirection() {
        assertTrue(StickerTagQuery(" ❤\uFE0F ").matches(listOf("❤")))
        assertTrue(StickerTagQuery("❤").matches(listOf("❤\uFE0E")))
        assertTrue(StickerTagQuery("❤\u200D🔥").matches(listOf("❤\uFE0F\u200D🔥")))
        assertFalse(StickerTagQuery("👍🏻").matches(listOf("👍🏿")))
        assertFalse(StickerTagQuery("❤\u200D🔥").matches(listOf("❤🔥")))
    }

    @Test fun canonicalCaseInsensitiveTagSearchAndEmptyFilter() {
        assertTrue(StickerTagQuery(" café ").matches(listOf("CAFE\u0301 menu")))
        assertTrue(StickerTagQuery(" спасибо ").matches(listOf("Большое СПАСИБО")))
        assertFalse(StickerTagQuery("здорово").matches(listOf("спасибо")))
        val empty = StickerTagQuery(" \uFE0F ")
        assertFalse(empty.isActive)
        assertTrue(empty.matches(emptyList()))
    }

    @Test fun equivalentPresentationDoesNotRequireANewViewport() {
        assertEquals(StickerTagQuery(" ❤\uFE0F ").viewportKey, StickerTagQuery("❤").viewportKey)
        assertEquals(StickerTagQuery("café").viewportKey, StickerTagQuery("cafe\u0301").viewportKey)
        assertEquals(StickerTagQuery("").viewportKey, StickerTagQuery(" \uFE0F ").viewportKey)
        assertNotEquals(StickerTagQuery("кот").viewportKey, StickerTagQuery("пёс").viewportKey)
    }

    @Test fun backClosesPreviewThenFilterThenPanel() {
        assertEquals(StickerPickerBack.ClosePreview, stickerPickerBack(hasPreview = true, emoji = false, hasQuery = true))
        assertEquals(StickerPickerBack.ClearQuery, stickerPickerBack(hasPreview = false, emoji = false, hasQuery = true))
        assertEquals(StickerPickerBack.Dismiss, stickerPickerBack(hasPreview = false, emoji = false, hasQuery = false))
        assertEquals(StickerPickerBack.Dismiss, stickerPickerBack(hasPreview = false, emoji = true, hasQuery = true))
    }

    @Test fun queryLimitDoesNotSplitSurrogatePair() {
        assertEquals("a".repeat(63), limitStickerQuery("a".repeat(63) + "🔥"))
        assertEquals("a".repeat(62) + "🔥", limitStickerQuery("a".repeat(62) + "🔥x"))
        assertEquals("стикер", limitStickerQuery("стикер"))
    }
}
