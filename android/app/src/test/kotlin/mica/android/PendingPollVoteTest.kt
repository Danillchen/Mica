package mica.android

import org.junit.Assert.*
import org.junit.Test

class PendingPollVoteTest {
    private val pending = PendingPollVote(setOf(1L), setOf(2L))

    @Test fun ordinaryRefreshReorderAndAddedAnswersKeepUnsentChoice() {
        val confirmed = setOf(1L)
        assertTrue(pending.validFor(confirmed, linkedSetOf(1L, 2L), closed = false))
        assertTrue(pending.validFor(confirmed, linkedSetOf(3L, 2L, 1L), closed = false))
    }

    @Test fun missingAnswerOrClosedPollDropsTheChoice() {
        assertFalse(pending.validFor(setOf(1L), setOf(1L, 3L), closed = false))
        assertFalse(pending.validFor(setOf(1L), setOf(1L, 2L), closed = true))
    }

    @Test fun changedConfirmedChoiceTakesPrecedenceIncludingAcknowledgement() {
        val available = setOf(1L, 2L, 3L)
        assertFalse(pending.validFor(setOf(2L), available, closed = false))
        assertFalse(pending.validFor(setOf(3L), available, closed = false))
    }

    @Test fun tappingConfirmedAnswerKeepsTheVoteAndCancelsAnyPendingChange() {
        val confirmed = setOf(1L)
        fun visibleChoice(answerId: Long) = choosePollAnswer(confirmed, answerId)?.answers ?: confirmed
        assertEquals(confirmed, visibleChoice(1L))
        assertEquals(setOf(2L), visibleChoice(2L))
        assertEquals(confirmed, visibleChoice(1L))
        assertNull(choosePollAnswer(confirmed, 1L))
        assertFalse(PendingPollVote(confirmed, emptySet()).validFor(confirmed, setOf(1L, 2L), closed = false))
    }

    @Test fun repeatedTapOnPendingAnswerKeepsItSelected() {
        for (confirmed in listOf(emptySet(), setOf(1L))) {
            val first = choosePollAnswer(confirmed, 2L)
            assertEquals(setOf(2L), first?.answers)
            assertEquals(first, choosePollAnswer(confirmed, 2L))
        }
    }
}
