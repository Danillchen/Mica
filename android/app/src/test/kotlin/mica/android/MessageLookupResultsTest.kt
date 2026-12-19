package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageLookupResultsTest {
    private data class Row(val id: String, val removed: Boolean = false)
    private data class Hit(val id: String, val text: String)

    private fun availability(rows: List<Row>, archivedIds: Set<String> = emptySet()) =
        MessageLookupAvailability.from(rows, archivedIds, Row::id, Row::removed)

    @Test fun anExistingCachedResultLosesDisplayCopyAndJumpWhenATombstoneArrives() {
        val hit = Hit("21", "already returned before the removal")
        val unrelated = Hit("22", "another remote result")
        val cached = listOf(hit, unrelated)

        val before = availability(listOf(Row("21")))
        assertEquals(cached, before.merge(emptyList(), cached, Hit::id))
        assertTrue(before.canDisplay("21"))
        assertTrue(before.canJump("21"))

        val after = availability(listOf(Row("21", removed = true)))
        assertEquals(listOf(unrelated), after.merge(emptyList(), cached, Hit::id))
        assertFalse(after.canDisplay("21"))
        assertFalse(after.canJump("21"))
        assertTrue(after.canDisplay("22"))
        assertFalse(after.canJump("22"))
    }

    @Test fun archiveHidesExactIdsEvenWithoutACanonicalRowButUnknownHitsStayAvailable() {
        val archive = Hit("12", "archived ID")
        val staleArchive = Hit("13", "stale local copy of an archived ID")
        val unknown = Hit("112", "a different exact ID")
        val policy = availability(listOf(Row("13")), archivedIds = setOf("12", "13"))

        assertEquals(listOf(unknown), policy.merge(listOf(staleArchive), listOf(archive, unknown), Hit::id))
        assertFalse(policy.canDisplay("13"))
        assertFalse(policy.canJump("13"))
        assertTrue(policy.canDisplay("112"))
        assertFalse(policy.canJump("112"))
    }

    @Test fun aKnownTombstoneWinsEvenIfTheSameIdAlsoHasALiveRowInTheSnapshot() {
        val found = listOf(Hit("21", "stale duplicate"))
        val rows = listOf(Row("21", removed = true), Row("21"))
        for (timeline in listOf(rows, rows.reversed())) {
            val policy = availability(timeline)
            assertTrue(policy.merge(found, found, Hit::id).isEmpty())
            assertFalse(policy.canJump("21"))
        }
    }

    @Test fun keepsLocalPriorityAndOriginalOrderAmongUnrelatedCachedHits() {
        val firstLocal = Hit("3", "local text")
        val secondLocal = Hit("4", "another local hit")
        val remote = listOf(Hit("2", "first remote hit"), Hit("3", "stale remote duplicate"),
            Hit("1", "second remote hit"), Hit("2", "duplicate remote hit"))
        val policy = availability(listOf(Row("3"), Row("4")))
        assertEquals(listOf(firstLocal, secondLocal, remote[0], remote[2]),
            policy.merge(listOf(firstLocal, secondLocal), remote, Hit::id))
        assertTrue(policy.canJump("4"))
        assertFalse(policy.canJump("1"))
    }
}
