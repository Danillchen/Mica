package mica.android

import org.junit.Assert.*
import org.junit.Test

class StickerPickerNavigationTest {
    @Test fun directPackOnlyAppliesToInitialSuccessfulLoad() {
        val nav = StickerPickerNavigation(42)
        val packs = listOf(11L, 42L)
        assertEquals(42L, nav.recentLoaded(nav.revision, packs, true)?.packId)
        nav.explicitChoice()
        assertEquals(StickerPickerNavigation.Accepted(null), nav.recentLoaded(nav.revision, packs, true))
        assertEquals(StickerPickerNavigation.Accepted(null), nav.recentLoaded(nav.revision, packs, false))
    }

    @Test fun chooseRecentWhileOpeningPackInvalidatesOutstandingResult() {
        val nav = StickerPickerNavigation(42)
        val inFlight = nav.revision
        nav.explicitChoice()
        assertNull(nav.recentLoaded(inFlight, listOf(42L), true))
        assertEquals(StickerPickerNavigation.Accepted(null), nav.recentLoaded(nav.revision, listOf(42L), true))
    }

    @Test fun defaultOpensFirstAvailablePackOnlyIfNoRecents() {
        val packs = listOf(7L, 9L)
        val empty = StickerPickerNavigation(null)
        assertEquals(7L, empty.recentLoaded(empty.revision, packs, false)?.packId)
        assertEquals(StickerPickerNavigation.Accepted(null), empty.recentLoaded(empty.revision, packs, false))
        val populated = StickerPickerNavigation(null)
        assertEquals(StickerPickerNavigation.Accepted(null), populated.recentLoaded(populated.revision, packs, true))
    }
}
