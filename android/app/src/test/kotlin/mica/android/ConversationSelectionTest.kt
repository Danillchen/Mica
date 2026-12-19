package mica.android

import org.junit.Assert.*
import org.junit.Test

class ConversationSelectionTest {
    private data class Row(val id: String, val removed: Boolean = false, val text: String = id)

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

    private fun resolve(ids: Set<String>, rows: List<Row>, confirmed: Boolean) =
        resolveConversationSelection(ids, rows, confirmed, Row::id, Row::removed)
}
