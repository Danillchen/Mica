package mica.android

import java.util.concurrent.CancellationException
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

    @Test fun rapidRepeatAndReentrantSubmitNeverHandOffTwice() {
        val draft = filledDraft("Когда?", listOf("Утром", "Вечером"))
        val submission = PollSubmission()
        var handoffs = 0

        assertEquals(Result.Unavailable, submission.start(draft, false) { handoffs++ })
        assertEquals(Result.Unavailable, submission.start(PollDraft(), true) { handoffs++ })
        assertEquals(Result.Started, submission.start(draft, true) {
            assertSame(draft, it)
            handoffs++
            assertEquals(Result.Unavailable, submission.start(draft, true) { handoffs++ })
        })
        assertEquals(Result.Unavailable, submission.start(draft, true) { handoffs++ })
        assertEquals(1, handoffs)
    }

    @Test fun synchronousFailureRetainsTheDraftAndAllowsExplicitRetry() {
        val draft = filledDraft("Когда?", listOf("Утром", "Вечером"))
        val submission = PollSubmission()
        assertEquals(Result.Failed, submission.start(draft, true) { error("Fixture handoff failure") })
        assertThrows(CancellationException::class.java) {
            submission.start(draft, true) { throw CancellationException() }
        }
        assertEquals(Result.Started, submission.start(draft, true) {
            assertEquals(listOf("Утром", "Вечером"), it.answers)
        })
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
