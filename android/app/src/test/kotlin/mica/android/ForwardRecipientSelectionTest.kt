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

    @Test fun reconnectDisablesConfirmationWithoutChangingTheOriginalRowsOrRecipient() {
        val source = ForwardSourceScope("source", 4, "owner")
        val ids = linkedSetOf("21", "22")
        val prompt = requireNotNull(ForwardMessagePrompt.open(source, ids))
        val before = Recipient("b", "Before")
        val chosen = ForwardRecipientSelection(before.id)
        assertTrue(prompt.source.canConfirm(source, connectionReady = true))

        assertFalse(prompt.source.canConfirm(source, connectionReady = false))
        assertSame(before, chosen.resolve(listOf(before)).recipient)
        ids.clear()
        assertEquals(setOf("21", "22"), prompt.messageIds)

        val renamed = before.copy(title = "After")
        assertTrue(prompt.source.canConfirm(source, connectionReady = true))
        assertSame(renamed, chosen.resolve(listOf(renamed)).recipient)
    }

    @Test fun anOldPromptCannotBeConfirmedFromAnUnprovenOrDifferentOpeningEvenIfOnline() {
        val source = ForwardSourceScope("source", 4, "owner")
        val prompt = requireNotNull(ForwardMessagePrompt.open(source, setOf("21")))
        val otherScopes = listOf(null, source.copy(chatId = "other"), source.copy(opening = 5),
            source.copy(accountId = "another"), source.copy(accountId = null))
        for (different in otherScopes) assertFalse(prompt.source.canConfirm(different, connectionReady = true))

        assertNull(ForwardMessagePrompt.open(source, emptySet()))
    }

    @Test fun queuedRejectionReenablesConfirmationWithoutAnAttemptOrAutomaticRetry() {
        val events = mutableListOf<ForwardDispatchPhase>()
        val queued = ForwardDispatchAttempt(setOf("21", "22"), events::add)
        assertEquals(ForwardDispatchPhase.Queued, queued.phase)
        assertTrue(queued.phase.blocksConfirmation)
        // The network or recipient is no longer available while waiting for the send lock.
        assertTrue(queued.finishWithoutAttempt())
        assertFalse(queued.phase.blocksConfirmation)
        assertFalse(queued.markDispatchAttempt())
        assertEquals(listOf(ForwardDispatchPhase.NotAttempted), events)
    }

    @Test fun allOriginalRowsAreCheckedBeforeDispatchAndOnlyTheRemainingRowAfterItStarts() {
        val removed = mutableSetOf("22")
        val queued = ForwardDispatchAttempt(setOf("21", "22"))
        assertFalse(queued.allowsNext("21", removed::contains))
        removed.clear()
        assertTrue(queued.allowsNext("21", removed::contains))
        assertTrue(queued.markDispatchAttempt())

        removed.add("21")
        assertTrue(queued.allowsNext("22", removed::contains))
        removed.add("22")
        assertFalse(queued.allowsNext("22", removed::contains))
        assertFalse(queued.allowsNext("23", removed::contains))
    }

    @Test fun cancellingTheExactWaitingAttemptCannotCancelOrReopenAnotherPrompt() {
        val events = mutableListOf<ForwardDispatchPhase>()
        val first = ForwardDispatchAttempt(setOf("21"), events::add)
        val next = ForwardDispatchAttempt(setOf("21"), events::add)

        assertTrue(first.cancelIfQueued())
        assertFalse(first.markDispatchAttempt())
        assertFalse(first.finishWithoutAttempt())
        assertEquals(ForwardDispatchPhase.Queued, next.phase)

        assertTrue(next.markDispatchAttempt())
        assertTrue(next.markDispatchAttempt()) // Another original request must not emit another start.
        assertFalse(next.cancelIfQueued())
        assertFalse(next.finishWithoutAttempt())
        assertEquals(listOf(ForwardDispatchPhase.Cancelled, ForwardDispatchPhase.Attempted), events)
    }
}
