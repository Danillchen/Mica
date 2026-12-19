package mica.android

import org.junit.Assert.*
import org.junit.Test

class ConversationSelectionTest {
    private data class Row(val id: String, val removed: Boolean = false, val text: String = id, val owned: Boolean = true)
    private val deleteScope = ConversationDeleteScope("chat", 7L, "owner", 3L, 1L)

    @Test fun optionsAndBackUseOnlyLiveRowsAndPreserveTimelineOrder() {
        val rows = listOf(Row("first"), Row("not-selected"), Row("last"))
        val selection = resolve(setOf("last", "first"), rows, confirmed = true)
        assertEquals(setOf("first", "last"), selection.retainedIds)
        assertEquals(setOf("first", "last"), selection.visibleIds)
        assertEquals(listOf(rows[0], rows[2]), selection.visible)
    }

    @Test fun tombstonesDontRemainSelectedOrConsumeBackWhenAlone() {
        val selection = resolve(setOf("removed"), listOf(Row("removed", removed = true)), confirmed = false)
        assertTrue(selection.retainedIds.isEmpty())
        assertTrue(selection.visibleIds.isEmpty())
        assertTrue(selection.visible.isEmpty())
    }

    @Test fun missingIdsWaitThroughRefreshButCannotBeActedOnUntilPresentAgain() {
        val refreshing = resolve(setOf("a", "b"), listOf(Row("a")), confirmed = false)
        assertEquals(setOf("a", "b"), refreshing.retainedIds)
        assertEquals(listOf(Row("a")), refreshing.visible)
        val restored = resolve(refreshing.retainedIds, listOf(Row("a"), Row("b")), confirmed = true)
        assertEquals(setOf("a", "b"), restored.visibleIds)
    }

    @Test fun confirmedSnapshotDropsOnlyMissingOrRemovedIdsAndDoesNotReanimateThem() {
        val selected = resolve(setOf("gone", "deleted", "live"), listOf(Row("deleted", true), Row("live")), confirmed = true)
        assertEquals(setOf("live"), selected.retainedIds)
        val later = resolve(selected.retainedIds, listOf(Row("gone"), Row("deleted"), Row("live")), confirmed = true)
        assertEquals(listOf(Row("live")), later.visible)
    }

    @Test fun pendingIdsResolveToCurrentRowsAndNeverToADeletedOrObsoleteObject() {
        val ids = setOf("live", "deleted")
        val original = resolve(ids, listOf(Row("live", text = "old body"), Row("deleted")), confirmed = true)
        val updated = resolve(original.retainedIds, listOf(Row("live", text = "new body"), Row("deleted", true)), confirmed = true)
        assertEquals(listOf(Row("live", text = "new body")), updated.visible)
        assertEquals(setOf("live"), updated.retainedIds)
        assertNull(updated.completeActionTargets(ids))
        assertEquals(listOf(Row("live", text = "new body")), updated.completeActionTargets(setOf("live")))
        assertNull(updated.completeActionTargets(emptySet()))
    }

    @Test fun aTombstoneWinsEvenInAnUnstableDuplicateSnapshot() {
        for (rows in listOf(listOf(Row("a"), Row("a", true)), listOf(Row("a", true), Row("a")))) {
            assertTrue(resolve(setOf("a"), rows, confirmed = false).visible.isEmpty())
        }
    }

    @Test fun oneMissingOrDeletedMessageAbortsWholeConfirmedBatch() {
        val delete = ConfirmedConversationDelete(deleteScope, listOf("12", "13"), forEveryone = true)
        val a = Row("12")
        val b = Row("13")
        assertNull(resolveDelete(delete, listOf(a)))
        assertNull(resolveDelete(delete, listOf(a, b.copy(removed = true))))
        assertNull(resolveDelete(delete, listOf(a, b, b.copy(removed = true))))
        assertNull(resolveDelete(delete, listOf(a, b, b.copy(text = "ambiguous duplicate"))))
        assertNull(resolveDelete(delete, listOf(a, b), observed = setOf("13")))
        assertEquals(listOf(a, b), resolveDelete(delete, listOf(a, b), observed = setOf("14")))
    }

    @Test fun aQueuedBatchDoesNotDispatchAfterNewlyObservedRemoval() {
        val delete = ConfirmedConversationDelete(deleteScope, listOf("13", "12"), forEveryone = false)
        val original = listOf(Row("12"), Row("13"), Row("14"))
        assertNotNull(resolveDelete(delete, original)) // The sheet just confirmed the whole set.
        val dispatched = mutableListOf<List<String>>()
        fun dispatch(observed: Set<String>) = resolveDelete(delete, original, observed = observed)?.let {
            dispatched.add(it.map(Row::id))
        }
        dispatch(setOf("13")) // The timeline has not yet merged the notification.
        assertTrue(dispatched.isEmpty())
        dispatch(emptySet())
        assertEquals(listOf(listOf("13", "12")), dispatched)
    }

    @Test fun exactConfirmedOrderAndModeArePreservedButRightsAreFresh() {
        val ids = mutableListOf("13", "12")
        val everyone = ConfirmedConversationDelete(deleteScope, ids, forEveryone = true)
        ids[0] = "14"
        val fresh = listOf(Row("12", text = "fresh"), Row("13"), Row("14"))
        assertEquals(listOf("13", "12"), everyone.numericIds?.map { it.toString() })
        assertEquals(listOf(fresh[1], fresh[0]), resolveDelete(everyone, fresh))
        val changedRights = listOf(Row("12", owned = false), Row("13"))
        assertNull(resolveDelete(everyone, changedRights))
        val local = ConfirmedConversationDelete(deleteScope, everyone.messageIds, forEveryone = false)
        assertEquals(changedRights.asReversed(), resolveDelete(local, changedRights))
    }

    @Test fun sameIdsInNewChatOpeningAccountOrSessionDoNotRevalidate() {
        val delete = ConfirmedConversationDelete(deleteScope, listOf("12", "13"), forEveryone = false)
        val sameRows = listOf(Row("12"), Row("13"))
        for (different in listOf(deleteScope.copy(chatId = "other"), deleteScope.copy(opening = 8L),
            deleteScope.copy(accountId = "other"), deleteScope.copy(sessionEpoch = 4L), deleteScope.copy(accountLifetime = 2L))) {
            assertNull(resolveDelete(delete, sameRows, current = different))
        }
    }

    @Test fun invalidOrDuplicateConfirmedIdsCannotProduceAnOperation() {
        for (ids in listOf(emptyList(), listOf("12", "12"), listOf("12", "0"), listOf("12", "-1"),
            listOf("12", "bad"), listOf("12", "012"), listOf("12", "+13"))) {
            val delete = ConfirmedConversationDelete(deleteScope, ids, forEveryone = true)
            assertNull(delete.numericIds)
            assertNull(resolveDelete(delete, listOf(Row("12"), Row("13"))))
        }
    }

    @Test fun anOpenDeletePromptNeverAdoptsAReconnectedSessionOrDifferentOpening() {
        val prompt = checkNotNull(ConversationDeletePrompt.open(deleteScope, listOf("12", "13")))
        val reconnected = deleteScope.copy(sessionEpoch = 4L)
        val reopened = deleteScope.copy(opening = 8L)
        val switchedAccount = deleteScope.copy(accountId = "different")
        for (replacement in listOf(reconnected, reopened, switchedAccount)) {
            assertTrue(prompt.isObsolete(replacement))
            assertFalse(prompt.canConfirm(replacement))
            assertNull(prompt.confirm(replacement, forEveryone = true))
        }
        val explicitlyOpenedAgain = checkNotNull(ConversationDeletePrompt.open(reconnected, listOf("12", "13")))
        assertEquals(reconnected, explicitlyOpenedAgain.confirm(reconnected, true)?.scope)
    }

    @Test fun aTemporarilyUnknownScopeNeverDispatchesOrChangesTheOriginalSelection() {
        val ids = mutableListOf("13", "12")
        assertNull(ConversationDeletePrompt.open(null, ids))
        assertNull(ConversationDeletePrompt.open(deleteScope, listOf("12", "12")))
        val prompt = checkNotNull(ConversationDeletePrompt.open(deleteScope, ids))
        ids[0] = "14"
        assertFalse(prompt.isObsolete(null))
        assertFalse(prompt.canConfirm(null))
        assertNull(prompt.confirm(null, forEveryone = false))
        val original = checkNotNull(prompt.confirm(deleteScope, forEveryone = true))
        assertEquals(deleteScope, original.scope)
        assertEquals(listOf("13", "12"), original.messageIds)
        assertTrue(original.forEveryone)
    }

    private fun resolveDelete(
        delete: ConfirmedConversationDelete,
        rows: List<Row>,
        current: ConversationDeleteScope = deleteScope,
        observed: Set<String> = emptySet()
    ) = delete.resolve(current, rows, Row::id, Row::removed, observed::contains) { row, everyone -> !everyone || row.owned }

    private fun resolve(ids: Set<String>, rows: List<Row>, confirmed: Boolean) =
        resolveConversationSelection(ids, rows, confirmed, Row::id, Row::removed)
}
