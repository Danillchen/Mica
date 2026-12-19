package mica.android

import org.junit.Assert.*
import org.junit.Test

class ConversationPollDraftStoreTest {
    private val account = ConversationPollDraftAccount("account-a", 1)
    private val chatA = ConversationPollDraftTarget(account, "chat-a", 1)
    private val chatB = ConversationPollDraftTarget(account, "chat-b", 2)

    @Test fun leavingForHistoryAndReopeningExactChatKeepsTheQuestionAndOptionOrder() {
        val original = sampleDraft()
        val stored = checkNotNull(ConversationPollDraftStore(account).update(chatA, chatA, PollSubmission.Editing) { original })
        val thenB = checkNotNull(stored.update(chatB, chatB, PollSubmission.Editing) { it.withQuestion("Другой вопрос") })
        val reopenedA = chatA.copy(conversationGeneration = 3)

        assertNull(stored.draftFor(chatB))
        assertEquals(original, thenB.draftFor(reopenedA))
        assertEquals(listOf("Первый", "Второй", ""), thenB.draftFor(reopenedA)?.answers)
        assertEquals("Другой вопрос", thenB.draftFor(chatB)?.question)
        assertNull(thenB.update(chatA, reopenedA, PollSubmission.Editing) { PollDraft() })
        assertNull(thenB.discard(chatA, reopenedA, PollSubmission.Editing))
        assertNull(thenB.update(chatB, reopenedA, PollSubmission.Editing) { PollDraft() })
    }

    @Test fun pendingOrUnconfirmedCannotChangeOrDiscardAndKnownRejectionCanContinue() {
        val original = sampleDraft()
        val initial = checkNotNull(ConversationPollDraftStore(account).update(chatA, chatA, PollSubmission.Editing) { original })
        for (blocked in listOf(PollSubmission.Sending, PollSubmission.Unconfirmed, PollSubmission.Accepted)) {
            assertNull(initial.update(chatA, chatA, blocked) { it.withQuestion("Не сохранять") })
            assertNull(initial.discard(chatA, chatA, blocked))
            assertEquals(original, initial.draftFor(chatA))
        }
        val editing = PollSubmission.Unconfirmed.historyChecked(confirmed = false)
        val retry = checkNotNull(initial.update(chatA, chatA, editing) { it.withQuestion("После проверки") })
        assertEquals("После проверки", retry.draftFor(chatA)?.question)
        val rejected = checkNotNull(retry.update(chatA, chatA, PollSubmission.Rejected) { it.withQuestion("После отказа") })
        assertEquals("После отказа", rejected.draftFor(chatA)?.question)
    }

    @Test fun discardAndConfirmedAcceptanceClearOnlyMatchingChatAndLifetime() {
        val a = checkNotNull(ConversationPollDraftStore(account).update(chatA, chatA, PollSubmission.Editing) { sampleDraft() })
        val both = checkNotNull(a.update(chatB, chatB, PollSubmission.Editing) { it.withQuestion("Другой вопрос") })
        val acceptedA = both.accepted(account, chatA.chatId)
        assertNull(acceptedA.draftFor(chatA))
        assertEquals("Другой вопрос", acceptedA.draftFor(chatB)?.question)
        assertSame(acceptedA, acceptedA.accepted(account.copy(lifetime = 2), chatB.chatId))
        assertSame(acceptedA, acceptedA.discard(chatA, chatA, PollSubmission.Editing))
        val discardB = checkNotNull(acceptedA.discard(chatB, chatB, PollSubmission.Rejected))
        assertNull(discardB.draftFor(chatB))
    }

    @Test fun signOutAndSameAccountReauthenticationNeverRestorePreviousLifetime() {
        val initial = checkNotNull(ConversationPollDraftStore(account).update(chatA, chatA, PollSubmission.Editing) { sampleDraft() })
        val signedOut = ConversationPollDraftStore()
        val loggedInAgain = account.copy(lifetime = 2)
        val newTarget = chatA.copy(account = loggedInAgain)

        assertNull(signedOut.draftFor(chatA))
        assertNull(initial.draftFor(newTarget))
        val restarted = ConversationPollDraftStore(loggedInAgain)
        assertNull(restarted.draftFor(newTarget))
        assertNull(restarted.update(chatA, newTarget, PollSubmission.Editing) { sampleDraft() })
        val wroteNew = checkNotNull(restarted.update(newTarget, newTarget, PollSubmission.Editing) { it.withQuestion("Новый черновик") })
        assertSame(wroteNew, wroteNew.accepted(account, newTarget.chatId))
    }

    @Test fun successiveTransformsPreserveEarlierEditsAndEmptyExtraRows() {
        val first = checkNotNull(ConversationPollDraftStore(account).update(chatA, chatA, PollSubmission.Editing) { it.addOption() })
        assertEquals(3, first.draftFor(chatA)?.options?.size)
        val second = checkNotNull(first.update(chatA, chatA, PollSubmission.Editing) { it.withQuestion("Вопрос") })
        val third = checkNotNull(second.update(chatA, chatA, PollSubmission.Editing) {
            it.withOptionText(it.options[1].id, "Ответ")
        })
        assertEquals("Вопрос", third.draftFor(chatA)?.question)
        assertEquals(listOf("", "Ответ", ""), third.draftFor(chatA)?.answers)
    }

    private fun sampleDraft() = PollDraft().withQuestion("Какой вариант?").addOption()
        .withOptionText(0, "Первый").withOptionText(1, "Второй")
}
