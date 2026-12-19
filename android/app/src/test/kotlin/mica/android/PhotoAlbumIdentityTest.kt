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
}
