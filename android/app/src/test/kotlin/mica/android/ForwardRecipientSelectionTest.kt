package mica.android

import org.junit.Assert.*
import org.junit.Test

class ForwardRecipientSelectionTest {
    private data class Recipient(val id: String, val title: String, val writable: Boolean = true)
    private fun ForwardRecipientSelection.resolve(current: List<Recipient>) =
        resolve(current, Recipient::id, Recipient::writable)

    @Test fun selectedIdResolvesTheFreshWritableObjectAfterRename() {
        val before = Recipient("b", "Before")
        val after = before.copy(title = "After")
        val choice = ForwardRecipientSelection(before.id)
        assertSame(before, choice.resolve(listOf(before)).recipient)
        assertSame(after, choice.resolve(listOf(Recipient("a", "Other"), after)).recipient)
    }

    @Test fun disappearingOrReadOnlyChoiceIsClearedWithoutFallingBack() {
        val chosen = Recipient("b", "Chosen")
        val other = Recipient("a", "Another")
        val choice = ForwardRecipientSelection(chosen.id)
        for (next in listOf(listOf(other), listOf(other, chosen.copy(writable = false)))) {
            val invalidated = choice.resolve(next)
            assertNull(invalidated.recipient)
            assertNull(invalidated.selection.id)
            assertNull(invalidated.selection.resolve(listOf(other, chosen)).recipient)
        }
    }

    @Test fun ambiguousRosterIdIsNotForwardedToAnArbitraryTarget() {
        val choice = ForwardRecipientSelection("b")
        val first = Recipient("b", "First")
        val conflicting = Recipient("b", "Conflict", writable = false)
        val resolved = choice.resolve(listOf(first, conflicting))
        assertNull(resolved.recipient)
        assertNull(resolved.selection.id)
    }

    @Test fun emptySelectionNeverChoosesTheOnlyAvailableChat() {
        val resolved = ForwardRecipientSelection().resolve(listOf(Recipient("b", "Only")))
        assertNull(resolved.recipient)
        assertNull(resolved.selection.id)
    }
}
