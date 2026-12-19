package mica.android

import mica.android.PollDraft.Issue
import mica.android.PollSubmission.Result
import org.junit.Assert.*
import org.junit.Test

class PollDraftTest {
    @Test fun temporarilyBlockedPollCanBeEditedAndSentWhenAvailableAgain() {
        val original = filledDraft("Когда встречаемся?", listOf("Утром", "Днём", "Вечером"))
        assertNull(original.issue(canPublish = true))
        assertEquals(Issue.Unavailable, original.issue(canPublish = false))

        val edited = original.withOptionText(original.options.last().id, "После работы")
        assertEquals(Issue.Unavailable, edited.issue(canPublish = false))
        assertNull(edited.issue(canPublish = true))
        assertEquals("Когда встречаемся?", edited.question)
        assertEquals(listOf("Утром", "Днём", "После работы"), edited.answers)
    }

    @Test fun availabilityDoesNotBypassDraftValidation() {
        assertEquals(Issue.MissingQuestion, filledDraft(" ", listOf("Утром", "Вечером")).issue(true))
        assertEquals(Issue.MissingOption, filledDraft("Когда?", listOf("Утром", " ")).issue(true))
        val duplicates = filledDraft("Когда?", listOf("Утром", "  УТРОМ ", "Вечером"))
        assertEquals(duplicates.options.take(2).map { it.id }.toSet(), duplicates.duplicateIds)
        assertEquals(Issue.DuplicateOptions, duplicates.issue(true))
    }

    @Test fun boundsAndStableIdsKeepTheCorrectOptionsAfterRemoval() {
        val empty = PollDraft()
        assertFalse(empty.canRemove)
        assertSame(empty, empty.removeOption(empty.options.first().id))
        var full = filledDraft("Когда?", List(PollDraft.MAX_OPTIONS) { "Вариант ${it + 1}" })
        assertFalse(full.canAdd)
        assertSame(full, full.addOption())
        val untouched = full.options[2]
        val removed = full.options[1]
        full = full.removeOption(removed.id).addOption()
        assertEquals(untouched, full.options[1])
        assertFalse(full.options.any { it.id == removed.id })
        assertEquals("", full.options.last().text)
        assertNull(full.withOptionText(full.options.last().id, "Новый вариант").issue(true))
    }

    @Test fun textCountsAndDiscardGuardMatchVisibleContent() {
        var draft = PollDraft().addOption().withQuestion(" ")
        assertFalse(draft.hasContent)
        val id = draft.options.last().id
        draft = draft.withOptionText(id, "а".repeat(PollDraft.OPTION_LIMIT))
        assertTrue(draft.hasContent)
        assertSame(draft, draft.withOptionText(id, "а".repeat(PollDraft.OPTION_LIMIT + 1)))
        assertSame(draft, draft.withQuestion("а".repeat(PollDraft.QUESTION_LIMIT + 1)))
        assertFalse(draft.removeOption(id).hasContent)
    }

    @Test fun savedDraftRetainsTextOrderAndBlankRowsAcrossRecreation() {
        val original = filledDraft("Когда встречаемся?", listOf("Утром", "", " Вечером "))
        val restored = PollDraft.restore(original.save())
        assertEquals(original.save(), restored.save())
        assertEquals(Issue.MissingOption, restored.issue(true))
        val added = restored.addOption()
        assertEquals(4, added.options.map { it.id }.distinct().size)
        assertEquals(listOf("", ""), PollDraft.restore(emptyList()).answers)
    }

    @Test fun savedPollDraftIsRestoredOnlyInItsOriginalChat() {
        val original = filledDraft("Вопрос", listOf("Один", "Два"))
        val saved = original.saveForChat("source-chat")
        assertEquals(original.save(), PollDraft.restoreForChat("source-chat", saved)?.save())
        assertNull(PollDraft.restoreForChat("other-chat", saved))
        assertNull(PollDraft.restoreForChat("source-chat", original.save()))
    }

    @Test fun inFlightHandoffDoesNotCloseEditorOrAllowAnotherSend() {
        val started = PollSubmission.Editing.start(available = true)
        assertEquals(PollSubmission.Sending, started)
        assertFalse(started.closesEditor)
        assertFalse(started.canSubmit)
        assertTrue(started.locksDraft)
        assertSame(started, started.start(available = true))
        assertSame(started, started.start(available = false))
        val accepted = started.complete(Result.Accepted)
        assertTrue(accepted.closesEditor)
        assertFalse(accepted.canSubmit)
        assertSame(accepted, accepted.complete(Result.Rejected))
    }

    @Test fun localRefusalAndKnownRejectionLeaveDraftEditableForExplicitRetry() {
        val draft = filledDraft("Когда?", listOf("Утром", "Вечером"))
        val refused = PollSubmission.Editing.start(available = false)
        val rejected = refused.start(available = true).complete(Result.Rejected)
        assertEquals(PollSubmission.Refused, refused)
        assertEquals(PollSubmission.Rejected, rejected)
        listOf(refused, rejected).forEach {
            assertTrue(it.canSubmit)
            assertFalse(it.locksDraft)
            assertFalse(it.closesEditor)
            assertEquals(PollSubmission.Sending, it.start(available = draft.issue(true) == null))
        }
        assertEquals(listOf("Утром", "Вечером"), draft.answers)
    }

    @Test fun unclearDeliveryDoesNotCloseOrRetryUntilExistingHistoryReview() {
        val unk = PollSubmission.Editing.start(available = true).complete(Result.Unconfirmed)
        assertFalse(unk.closesEditor)
        assertFalse(unk.canSubmit)
        assertTrue(unk.locksDraft)
        assertSame(unk, unk.start(available = true))
        assertSame(unk, unk.complete(Result.Rejected))
        assertTrue(unk.historyChecked(confirmed = true).closesEditor)
        assertTrue(unk.historyChecked(confirmed = false).canSubmit)
    }

    private fun filledDraft(question: String, answers: List<String>): PollDraft {
        var draft = PollDraft().withQuestion(question)
        repeat(answers.size - PollDraft.MIN_OPTIONS) { draft = draft.addOption() }
        answers.forEachIndexed { index, text ->
            draft = draft.withOptionText(draft.options[index].id, text)
        }
        return draft
    }
}
