package mica.android

import org.junit.Assert.*
import org.junit.Test

class CompletedPhotoOriginalsTest {
    @Test fun retentionDefaultsOffAndOptOutInvalidatesEarlierWindow() {
        val cache = CompletedPhotoOriginals()
        val original = byteArrayOf(1, 2)
        assertNull(cache.begin())
        assertNull(cache.get("photo"))
        cache.setEnabled(true)
        val token = checkNotNull(cache.begin())
        assertTrue(cache.complete(token, "photo", original))
        cache.setEnabled(false)
        assertNull(cache.get("photo"))
        assertFalse(cache.complete(token, "photo", original))
        cache.setEnabled(true)
        assertFalse(cache.complete(token, "photo", original))
        assertTrue(cache.complete(checkNotNull(cache.begin()), "photo", original))
    }

    @Test fun clearingTheCacheInvalidatesInFlightTokensWithoutChangingThePreference() {
        val cache = CompletedPhotoOriginals()
        cache.setEnabled(true)
        val old = checkNotNull(cache.begin())
        assertTrue(cache.complete(old, "one", byteArrayOf(1)))
        cache.clear()
        assertNull(cache.get("one"))
        assertFalse(cache.complete(old, "late", byteArrayOf(2)))
        assertTrue(cache.complete(checkNotNull(cache.begin()), "fresh", byteArrayOf(3)))
    }

    @Test fun capIsStrictlyLessThanTenMillionBytesAndEmptyIsRejected() {
        val cache = CompletedPhotoOriginals()
        cache.setEnabled(true)
        val active = checkNotNull(cache.begin())
        val almost = ByteArray(9_999_999)
        assertFalse(cache.complete(active, "empty", byteArrayOf()))
        assertFalse(cache.complete(active, "exact", ByteArray(10_000_000)))
        assertTrue(cache.complete(active, "almost", almost))
        assertEquals(almost.size, cache.get("almost")?.size)
    }

    @Test fun evictionUsesByteBudgetAndReturnsDefensiveCopies() {
        val cache = CompletedPhotoOriginals(budgetBytes = 6)
        cache.setEnabled(true)
        val active = checkNotNull(cache.begin())
        val first = byteArrayOf(1, 2)
        assertTrue(cache.complete(active, "keep", first))
        assertTrue(cache.complete(active, "evict", byteArrayOf(3, 4)))
        first[0] = 9
        val data = checkNotNull(cache.get("keep"))
        assertArrayEquals(byteArrayOf(1, 2), data)
        data[1] = 9
        assertTrue(cache.complete(active, "new", byteArrayOf(5, 6, 7)))
        assertNull(cache.get("evict"))
        assertArrayEquals(byteArrayOf(1, 2), cache.get("keep"))
        assertFalse(cache.complete(active, "too-large", ByteArray(7)))
    }
}
