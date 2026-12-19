package mica.android

import org.junit.Assert.*
import org.junit.Test

class CompletedPlaybackOriginalsTest {
    @Test fun publicationRequiresEveryExpectedByteAndSuccessfulPrepare() {
        val memory = PlaybackOriginalMemory()
        assertNull(memory.request("chat-a", "message/a/1"))
        memory.setEnabled(true)
        val key = checkNotNull(memory.request("chat-a", "message/a/1"))
        val media = checkNotNull(memory.begin(key, 3))
        memory.append(media, byteArrayOf(1, 2), 2)
        assertNull(memory.get("chat-a", "message/a/1"))
        assertFalse(memory.prepared(media))

        val complete = checkNotNull(memory.begin(key, 3))
        memory.append(complete, byteArrayOf(1, 2), 2)
        memory.append(complete, byteArrayOf(3, 9), 1)
        assertNull(memory.get("chat-a", "message/a/1"))
        assertTrue(memory.prepared(complete))
        assertNull(memory.get("chat-b", "message/a/1"))
        assertNull(memory.get("chat-a", "message/v/1"))
        val bytes = checkNotNull(memory.get("chat-a", "message/a/1"))
        assertArrayEquals(byteArrayOf(1, 2, 3), bytes)
        bytes[0] = 9
        assertArrayEquals(byteArrayOf(1, 2, 3), memory.get("chat-a", "message/a/1"))
    }

    @Test fun unknownZeroAndTenMillionByteLengthsNeverReserveStorage() {
        val memory = PlaybackOriginalMemory()
        memory.setEnabled(true)
        val key = checkNotNull(memory.request("chat", "message/a/1"))
        assertNull(memory.begin(key, -1))
        assertNull(memory.begin(key, 0))
        assertNull(memory.begin(key, 10_000_000))
        assertNotNull(memory.begin(key, 9_999_999))
    }

    @Test fun clearAndOptOutInvalidateBothBufferedAndNotYetStartedCaptures() {
        val memory = PlaybackOriginalMemory()
        memory.setEnabled(true)
        val firstTicket = checkNotNull(memory.request("chat", "message/a/1"))
        val first = checkNotNull(memory.begin(firstTicket, 1))
        memory.append(first, byteArrayOf(1), 1)
        memory.clear()
        assertFalse(memory.prepared(first))
        assertNull(memory.begin(firstTicket, 1))
        val secondTicket = checkNotNull(memory.request("chat", "message/a/1"))
        val second = checkNotNull(memory.begin(secondTicket, 1))
        memory.append(second, byteArrayOf(1), 1)
        assertTrue(memory.prepared(second))
        memory.setEnabled(false)
        assertNull(memory.get("chat", "message/a/1"))
        memory.setEnabled(true)
        assertNull(memory.begin(secondTicket, 1))
    }

    @Test fun inFlightReservationsShareTheBoundAndCancellationReleasesTheSpace() {
        val memory = PlaybackOriginalMemory(budget = 6)
        memory.setEnabled(true)
        val one = checkNotNull(memory.request("chat", "one/a/1"))
        val two = checkNotNull(memory.request("chat", "two/a/1"))
        val first = checkNotNull(memory.begin(one, 4))
        assertNull(memory.begin(two, 3))
        memory.cancel(first)
        val second = checkNotNull(memory.begin(two, 4))
        memory.append(second, byteArrayOf(1, 2, 3, 4), 4)
        assertTrue(memory.prepared(second))
        val latest = checkNotNull(memory.begin(one, 3))
        assertNull(memory.get("chat", "two/a/1"))
        // A longer actual read may not be retained as a complete original.
        memory.append(latest, byteArrayOf(1, 2, 3, 4), 4)
        assertFalse(memory.prepared(latest))
        assertNotNull(memory.begin(two, 6))
    }
}
