package mica.android

import org.junit.Assert.*
import org.junit.Test

class DeletedArchiveTimelineTest {
    private data class Row(val id: String, val time: Long?, val deleted: Boolean = false)

    private fun merge(canonical: List<Row>, archived: List<Row>) =
        mergeDeletedArchiveTimeline(canonical, archived, Row::id, Row::time)

    @Test fun onlyConfirmedArchiveIdsRedactStaleCanonicalRows() {
        val ordinary = Row("10", 50)
        val stale = Row("9", 30)
        val canonical = listOf(ordinary, stale)
        val display = redactCanonicalArchiveMatches(canonical, setOf("9", "8"), Row::id) { it.copy(deleted = true) }
        assertSame(ordinary, display.first())
        assertEquals(stale.copy(deleted = true), display.last())
        assertSame(stale, canonical.last())
        assertFalse(stale.deleted)
        assertSame(canonical, redactCanonicalArchiveMatches(canonical, emptySet(), Row::id) { error("not called") })
    }

    @Test fun archivedOnlyRowsAreInsertedWithoutReplacingCanonicalRows() {
        val newest = Row("10", 50)
        val sameIdAlreadySanitized = Row("9", 30, true)
        val oldest = Row("7", 10)
        val canonical = listOf(newest, sameIdAlreadySanitized, oldest)
        val archive = listOf(Row("9", 99, true), Row("8", 20, true), Row("3", null, true))
        val display = merge(canonical, archive)
        assertEquals(listOf("10", "9", "8", "7", "3"), display.map(Row::id))
        assertSame(sameIdAlreadySanitized, display[1])
        assertEquals("7", canonical.last().id)
        assertTrue(display[2].deleted)
    }

    @Test fun restartWithoutCanonicalHistoryStillDisplaysTombstonesNewestFirst() {
        val archive = listOf(Row("19", 20, true), Row("2", 30, true), Row("100", 20, true), Row("3", null, true))
        assertEquals(listOf("2", "100", "19", "3"), merge(emptyList(), archive).map(Row::id))
    }

    @Test fun duplicateArchiveIdsDoNotProduceDuplicateLazyListKeys() {
        val first = Row("12", 40, true)
        val canonical = listOf(Row("10", 20))
        assertEquals(listOf(first, canonical.single()), merge(canonical, listOf(first, Row("12", 30, true))))
        assertSame(canonical, merge(canonical, listOf(Row("10", 10, true))))
    }
}
