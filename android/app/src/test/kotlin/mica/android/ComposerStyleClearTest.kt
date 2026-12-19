package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerStyleClearTest {
    @Test fun neverSplitsOneMentionIntoTwoAssociations() {
        // "@Анна" with the middle letters "нн" selected.
        assertTrue(composerStyleSpansAfterClear("USER_MENTION", 0, 5, 2, 4).isEmpty())
        assertTrue(composerStyleSpansAfterClear("USER_MENTION", 0, 5, 4, 2).isEmpty())
    }

    @Test fun removesTheWholeMentionEvenWhenTheSelectionOnlyTouchesOneCodeUnitInsideIt() {
        assertTrue(composerStyleSpansAfterClear("USER_MENTION", 3, 8, 1, 4).isEmpty())
        assertTrue(composerStyleSpansAfterClear("USER_MENTION", 3, 8, 7, 9).isEmpty())
        assertTrue(composerStyleSpansAfterClear("USER_MENTION", 3, 8, 3, 8).isEmpty())
    }

    @Test fun preservesDisjointAndAdjacentMentionsAndDoesNothingForACaret() {
        val untouched = listOf(ComposerStyleSpan(3, 8))
        assertEquals(untouched, composerStyleSpansAfterClear("USER_MENTION", 3, 8, 0, 3))
        assertEquals(untouched, composerStyleSpansAfterClear("USER_MENTION", 3, 8, 8, 11))
        assertEquals(untouched, composerStyleSpansAfterClear("USER_MENTION", 3, 8, 5, 5))
    }

    @Test fun keepsTheExactUnselectedPortionsOfStylesAndLinks() {
        val fragments = listOf(ComposerStyleSpan(0, 2), ComposerStyleSpan(4, 6))
        assertEquals(fragments, composerStyleSpansAfterClear("STRONG", 0, 6, 2, 4))
        assertEquals(fragments, composerStyleSpansAfterClear("LINK", 0, 6, 4, 2))
        assertEquals(listOf(ComposerStyleSpan(3, 6)), composerStyleSpansAfterClear("STRONG", 2, 6, 0, 3))
        assertEquals(listOf(ComposerStyleSpan(2, 4)), composerStyleSpansAfterClear("LINK", 2, 6, 4, 7))
        assertTrue(composerStyleSpansAfterClear("QUOTE", 2, 6, 1, 8).isEmpty())
    }
}
