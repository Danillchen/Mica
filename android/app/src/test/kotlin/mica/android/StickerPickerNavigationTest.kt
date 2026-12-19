package mica.android

import org.junit.Assert.*
import org.junit.Test

class StickerPickerNavigationTest {
    @Test fun directPackResolvesWithoutRecentMetadataAndOnlyOnce() {
        val nav = StickerPickerNavigation(42)
        val packs = listOf(11L, 42L)
        assertEquals(42L, nav.directPackLoaded(nav.revision, packs))
        assertNull(nav.directPackLoaded(nav.revision, packs))
        nav.explicitChoice()
        assertEquals(StickerPickerNavigation.Accepted(null), nav.recentLoaded(nav.revision, packs, true))
        assertEquals(StickerPickerNavigation.Accepted(null), nav.recentLoaded(nav.revision, packs, false))
    }

    @Test fun chooseRecentWhileOpeningPackInvalidatesOutstandingResult() {
        val nav = StickerPickerNavigation(42)
        val inFlight = nav.revision
        nav.explicitChoice()
        assertNull(nav.directPackLoaded(inFlight, listOf(42L)))
        assertNull(nav.directPackLoaded(nav.revision, listOf(42L)))
        assertNull(nav.recentLoaded(inFlight, listOf(42L), true))
        assertEquals(StickerPickerNavigation.Accepted(null), nav.recentLoaded(nav.revision, listOf(42L), true))
    }

    @Test fun directPackThatIsMissingKeepsRecentOrFirstPackFallback() {
        val packs = listOf(11L, 18L)
        val withRecent = StickerPickerNavigation(42)
        assertNull(withRecent.directPackLoaded(withRecent.revision, packs))
        assertEquals(StickerPickerNavigation.Accepted(null), withRecent.recentLoaded(withRecent.revision, packs, true))

        val withoutRecent = StickerPickerNavigation(42)
        assertNull(withoutRecent.directPackLoaded(withoutRecent.revision, packs))
        assertEquals(11L, withoutRecent.recentLoaded(withoutRecent.revision, packs, false)?.packId)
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
