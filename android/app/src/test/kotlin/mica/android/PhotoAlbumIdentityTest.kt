package mica.android

import java.math.BigInteger
import org.junit.Assert.*
import org.junit.Test

class PhotoAlbumIdentityTest {
    private class Photo(val id: Int, val caption: String)
    private fun key(message: String, photos: List<Photo>) =
        photoAlbumIdentity(message, photos) { BigInteger.valueOf(it.id.toLong()) }

    @Test fun replacementObjectsWithSameIdsKeepTheOpenViewer() {
        val before = listOf(Photo(51, "one"), Photo(82, "two"))
        val refreshed = listOf(Photo(51, "updated"), Photo(82, "other"))
        assertNotEquals(before, refreshed)
        assertEquals(key("message", before), key("message", refreshed))
    }

    @Test fun changingMessageOrderOrDuplicateCountNeverReusesTheOldPageIndex() {
        val album = listOf(Photo(1, ""), Photo(1, ""), Photo(2, ""))
        val original = key("message", album)
        assertNotEquals(original, key("other", album))
        assertNotEquals(original, key("message", album.reversed()))
        assertNotEquals(original, key("message", album.drop(1)))
        assertNotEquals(original, key("message", emptyList()))
    }

    @Test fun albumIdentityIsSnapshotNotLiveMutableInput() {
        val input = mutableListOf(Photo(42, "original"))
        val before = key("message", input)
        input.clear()
        assertEquals(listOf(BigInteger.valueOf(42L)), before.orderedIds)
        assertNotEquals(before, key("message", input))
    }

    @Test fun saveableOpenPhotoRestoresForExactAlbumIncludingRepeats() {
        val original = key("message", listOf(Photo(51, "one"), Photo(51, "repeated"), Photo(82, "three")))
        val refreshed = key("message", listOf(Photo(51, "new"), Photo(51, ""), Photo(82, "")))
        assertEquals(1, refreshed.restoreOpenPhoto(original.saveOpenPhoto(1)))
    }

    @Test fun savedOpenPhotoIsRejectedForReorderedEditedOrDifferentMessage() {
        val photos = listOf(Photo(51, ""), Photo(51, ""), Photo(82, ""))
        val saved = key("message", photos).saveOpenPhoto(1)
        assertNull(key("message", photos.reversed()).restoreOpenPhoto(saved))
        assertNull(key("message", photos.drop(1)).restoreOpenPhoto(saved))
        assertNull(key("other", photos).restoreOpenPhoto(saved))
    }

    @Test fun closedOrInvalidStateDoesNotReopenAlbum() {
        val album = key("message", listOf(Photo(51, "")))
        assertTrue(album.saveOpenPhoto(-1).isEmpty())
        assertNull(album.restoreOpenPhoto(emptyList()))
        assertNull(album.restoreOpenPhoto(listOf("message", "1", "51")))
        assertNull(album.restoreOpenPhoto(listOf("message", "0")))
        assertNull(album.restoreOpenPhoto(listOf("message", "invalid", "51")))
    }

    @Test fun noninteractiveAlbumNeitherStoresNorRestoresAnOpenViewer() {
        val album = key("message", listOf(Photo(51, ""), Photo(82, "")))
        val activeSnapshot = album.saveOpenPhoto(1, interactive = true)
        val inactiveSnapshot = album.saveOpenPhoto(1, interactive = false)

        assertNull(album.restoreOpenPhoto(activeSnapshot, interactive = false))
        assertNull(album.restoreOpenPhoto(inactiveSnapshot, interactive = true))
        assertEquals(1, album.restoreOpenPhoto(activeSnapshot, interactive = true))
    }
}
