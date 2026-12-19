package mica.android

import mica.android.ComposerTextChange.Range
import org.junit.Assert.*
import org.junit.Test

class ComposerTextChangeTest {
    @Test fun deletingSelectedFirstRepeatedWordDoesNotBoldRemainingIdenticalWord() {
        val before = "кот кот"
        val after = "кот"
        val hint = ComposerEditHint.fromField(before, after, 4, 0, 0, 0)
        assertNotNull(hint)
        val change = ComposerTextChange.between(before, after, hint)
        assertEquals(ComposerTextChange(0, 4, -4), change)
        assertNull(change.moveRange(0, 3, discardOnOverlap = false))
        assertEquals(Range(0, 3), change.moveRange(4, 7, discardOnOverlap = false))

        // Without the actual selection the original heuristic mistakes this for deleting the last word.
        val guessed = ComposerTextChange.between(before, after)
        assertEquals(Range(0, 3), guessed.moveRange(0, 3, discardOnOverlap = false))
    }

    @Test fun caretDisambiguatesForwardDeleteAndBackspaceInIdenticalCharacters() {
        val before = "ааа"
        val after = "аа"
        val forward = ComposerTextChange.between(before, after, ComposerEditHint.fromField(before, after, 1, 1, 1, 1))
        val backward = ComposerTextChange.between(before, after, ComposerEditHint.fromField(before, after, 1, 1, 0, 0))
        assertEquals(ComposerTextChange(1, 2, -1), forward)
        assertNull(forward.moveRange(1, 2, discardOnOverlap = false))
        assertEquals(ComposerTextChange(0, 1, -1), backward)
        assertEquals(Range(0, 1), backward.moveRange(1, 2, discardOnOverlap = false))
    }

    @Test fun insertingAnIdenticalEmojiAtStartShiftsStyleInUtf16Units() {
        val before = "😀😀"
        val after = "😀😀😀"
        val hint = ComposerEditHint.fromField(before, after, 0, 0, 2, 2)
        assertNotNull(hint)
        val change = ComposerTextChange.between(before, after, hint)
        assertEquals(ComposerTextChange(0, 0, 2), change)
        assertEquals(Range(2, 4), change.moveRange(0, 2, discardOnOverlap = false))
    }

    @Test fun unverifiedImeRewriteAndStaleOrMismatchedHintsUseTheFallback() {
        assertNull(ComposerEditHint.fromField("кот сегодня", "коты вчера", 0, 3, 4, 4))
        val stale = ComposerEditHint.replacing("ааа", 0, 1)
        assertEquals(ComposerTextChange(2, 3, -1), ComposerTextChange.between("ббб", "бб", stale))
        val wrongEnd = ComposerEditHint.replacing("кот кит", 0, 4)
        assertEquals(ComposerTextChange.between("кот кит", "кот"), ComposerTextChange.between("кот кит", "кот", wrongEnd))
    }

    @Test fun editWithinAStyleKeepsItsExtentButDropsAnOverlappingMention() {
        val original = "prefix @Галя suffix"
        val updated = original.replaceRange(9, 11, "ри")
        val change = ComposerTextChange.between(original, updated, ComposerEditHint.replacing(original, 9, 11))
        assertEquals(Range(7, 12), change.moveRange(7, 12, discardOnOverlap = false))
        assertNull(change.moveRange(7, 12, discardOnOverlap = true))
    }
}
