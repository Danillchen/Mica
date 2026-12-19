package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerEmojiInsertionTest {
    @Test
    fun insertsAtTheCaretRatherThanAppending() {
        val source = "До после"
        val result = insertComposerEmoji(source, source, 2, 2, "😀") as ComposerEmojiInsertion.Applied

        assertEquals("До😀 после", result.text)
        assertEquals(4, result.cursor)
        assertTrue(result.hint.matches(source, result.text))
    }

    @Test
    fun reversedSelectionReplacesTheExactDuplicateAndMovesMarksFromThatRange() {
        val source = "ok ok ok"
        val result = insertComposerEmoji(source, source, 5, 3, "❤️‍🔥") as ComposerEmojiInsertion.Applied
        val change = ComposerTextChange.between(source, result.text, result.hint)

        assertEquals("ok ❤️‍🔥 ok", result.text)
        assertEquals(3 + "❤️‍🔥".length, result.cursor)
        assertEquals(3, change.start)
        assertEquals(5, change.end)
        assertEquals(ComposerTextChange.Range(0, 2), change.moveRange(0, 2, false))
        assertEquals(ComposerTextChange.Range(result.cursor + 1, result.cursor + 3), change.moveRange(6, 8, false))
    }

    @Test
    fun rejectsTwoCodeUnitsWhenOnlyOneRemainsButAllowsAnExactLimitReplacement() {
        val source = "a".repeat(4095)
        assertEquals(ComposerEmojiInsertion.TooLong, insertComposerEmoji(source, source, 1, 1, "😀"))

        val result = insertComposerEmoji(source, source, 2, 1, "😀") as ComposerEmojiInsertion.Applied
        assertEquals(4096, result.text.length)
        assertTrue(result.text.toByteArray(Charsets.UTF_8).size > 4096)
        assertEquals(3, result.cursor)
    }

    @Test
    fun rejectsAStaleFieldOrOutOfBoundsSelectionInsteadOfGuessingAnInsertionPoint() {
        assertEquals(ComposerEmojiInsertion.DraftUnavailable, insertComposerEmoji("new", "old", 2, 2, "😀"))
        assertEquals(ComposerEmojiInsertion.DraftUnavailable, insertComposerEmoji("new", "new", -1, 2, "😀"))
        assertEquals(ComposerEmojiInsertion.DraftUnavailable, insertComposerEmoji("new", "new", 0, 4, "😀"))
    }

    @Test
    fun rejectsSplittingAnExistingSurrogatePairButPermitsReplacingTheEntirePair() {
        val source = "a😀b"
        assertEquals(ComposerEmojiInsertion.DraftUnavailable, insertComposerEmoji(source, source, 2, 2, "🌟"))
        assertEquals(ComposerEmojiInsertion.DraftUnavailable, insertComposerEmoji(source, source, 1, 2, "🌟"))
        val result = insertComposerEmoji(source, source, 3, 1, "🌟") as ComposerEmojiInsertion.Applied
        assertEquals("a🌟b", result.text)
        assertEquals(3, result.cursor)
    }
}
