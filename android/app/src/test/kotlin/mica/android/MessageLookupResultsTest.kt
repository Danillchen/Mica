package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageLookupResultsTest {
    private data class Row(val id: String, val removed: Boolean = false)
    private data class Hit(val id: String, val text: String, val rawBody: String? = text)

    private fun availability(rows: List<Row>, archivedIds: Set<String> = emptySet()) =
        MessageLookupAvailability.from(rows, archivedIds, Row::id, Row::removed)

    private fun canonical(hit: Hit, partial: Boolean = false, preservesText: Boolean = false) =
        MessageLookupCanonical.fromLoadedBody(hit.rawBody, partial, preservesText) { hit.copy(text = it) }
            ?.let { mapOf(hit.id to it) }.orEmpty()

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

    @Test fun liveEditThatNoLongerMatchesCannotFallBackToOldCachedTextOrAClickableResult() {
        val before = Hit("21", "Старый отчёт")
        val after = Hit("21", "Итоги встречи")
        val remote = Hit("22", "Архивный отчёт")
        val policy = availability(listOf(Row("21")))
        val beforeEdit = policy.mergeNormalSearch("  ОТЧЁТ  ", listOf(before), listOf(before, remote),
            canonical(before), Hit::id, Hit::rawBody)
        assertEquals(listOf(before, remote), beforeEdit)

        val afterEdit = policy.mergeNormalSearch("  ОТЧЁТ  ", emptyList(), listOf(before, remote),
            canonical(after), Hit::id, Hit::rawBody)
        assertEquals(listOf(remote), afterEdit)
        assertNull(afterEdit.associateBy(Hit::id)[before.id])
        assertTrue(policy.canJump(before.id)) // Still a live row, but no longer an actionable search result.
    }

    @Test fun matchingEditUsesNewestTextAndKeepsUnknownOrPartialRemoteHits() {
        val old = Hit("21", "Первый отчёт")
        val updated = Hit("21", "Исправленный отчёт")
        val knownPartial = Hit("22", "Частичный отчёт")
        val unknown = Hit("23", "Старый отчёт")
        val policy = availability(listOf(Row("21"), Row("22")))
        val result = policy.mergeNormalSearch("отчёт", listOf(updated), listOf(old, knownPartial, unknown),
            canonical(updated), Hit::id, Hit::rawBody)
        assertEquals(listOf(updated, knownPartial, unknown), result)
        assertEquals(updated.text, result.associateBy(Hit::id)[old.id]?.text)
    }

    @Test fun broaderServerOnlyMatchKeepsRelevanceButUsesCanonicalTextWhenKnown() {
        val cached = Hit("21", "Смета готова")
        val revised = Hit("21", "Обновили расчёт")
        val poll = Hit("22", "Голосование по бюджету")
        val policy = availability(listOf(Row("21"), Row("22")))
        assertFalse(matchesLocalMessageLookup(cached.text, "бюджет"))
        assertEquals(listOf(cached, poll), policy.mergeNormalSearch("бюджет", emptyList(), listOf(cached, poll),
            canonical(cached), Hit::id, Hit::rawBody))
        assertEquals(listOf(revised, poll), policy.mergeNormalSearch("бюджет", emptyList(), listOf(cached, poll),
            canonical(revised), Hit::id, Hit::rawBody))
    }

    @Test fun attachmentOnlyBroadMatchesStillHaveANonblankExactDisplayAndCopyText() {
        val fallback = Hit("21", "Вложение", rawBody = "")
        val previousCaption = Hit("21", "Старая подпись")
        val policy = availability(listOf(Row("21")))
        val now = canonical(fallback)
        for ((query, cached) in listOf("вложение" to fallback, "план.pdf" to fallback, "план.pdf" to previousCaption)) {
            val result = policy.mergeNormalSearch(query, emptyList(), listOf(cached), now, Hit::id, Hit::rawBody)
            assertEquals(listOf(fallback), result)
            assertEquals("Вложение", result.associateBy(Hit::id)[cached.id]?.text)
        }
    }

    @Test fun aRemovedMatchingCaptionCannotMatchViaTheNewAttachmentDisplayLabel() {
        val previousCaption = Hit("21", "Приложение к докладу")
        val policy = availability(listOf(Row("21")))
        val query = "ложение"
        assertTrue(matchesLocalMessageLookup("Вложение", query))
        assertTrue(matchesLocalMessageLookup(previousCaption.text, query))
        for (body in listOf(null, "", " \t")) {
            val result = policy.mergeNormalSearch(query, emptyList(), listOf(previousCaption),
                canonical(Hit("21", "Вложение", rawBody = body)), Hit::id, Hit::rawBody)
            assertEquals(emptyList<Hit>(), result)
            assertNull(result.associateBy(Hit::id)[previousCaption.id])
        }
    }

    @Test fun anActualCaptionAndAFallbackWithTheSameLabelAreNotEquivalentSearchEvidence() {
        val fallback = Hit("21", "Вложение", rawBody = null)
        val oldCaption = fallback.copy(rawBody = fallback.text)
        val unchanged = Hit("22", "Архивное вложение")
        val policy = availability(listOf(Row("21")))
        val now = canonical(fallback)
        assertEquals(oldCaption.text, fallback.text)
        assertEquals(listOf(unchanged), policy.mergeNormalSearch("вложение", emptyList(),
            listOf(oldCaption, unchanged), now, Hit::id, Hit::rawBody))
        assertEquals(listOf(fallback, unchanged), policy.mergeNormalSearch("вложение", emptyList(),
            listOf(fallback, unchanged), now, Hit::id, Hit::rawBody))
    }

    @Test fun missingTextFromAnIncompleteOrPreservingRowCannotEraseAKnownCachedMatch() {
        val before = Hit("21", "Приложение к докладу")
        val missing = Hit("21", "Вложение", rawBody = null)
        val policy = availability(listOf(Row("21")))
        for ((partial, preservesText) in listOf(true to false, false to true, true to true)) {
            val now = canonical(missing, partial = partial, preservesText = preservesText)
            assertEquals(listOf(before), policy.mergeNormalSearch("докладу", emptyList(), listOf(before),
                now, Hit::id, Hit::rawBody))
        }
        assertTrue(policy.mergeNormalSearch("докладу", emptyList(), listOf(before),
            canonical(missing), Hit::id, Hit::rawBody).isEmpty())
    }

    @Test fun normalProjectionStillRejectsTombstonesAndDoesNotChangeAuxiliaryProjection() {
        val old = Hit("21", "Старый отчёт")
        val current = Hit("21", "Итоги встречи")
        val both = canonical(current)
        val active = availability(listOf(Row("21")))
        assertEquals(listOf(old), active.merge(emptyList(), listOf(old), Hit::id))
        val removed = availability(listOf(Row("21", removed = true)))
        assertEquals(emptyList<Hit>(), removed.mergeNormalSearch("итоги", listOf(current), listOf(old), both, Hit::id, Hit::rawBody))
    }
}
