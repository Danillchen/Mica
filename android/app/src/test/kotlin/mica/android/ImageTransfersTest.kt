package mica.android

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ImageTransfersTest {
    @Test fun duplicateWaitsOutsideTheSlotAndReusesTheBitmap() = runBlocking {
        val transfers = ImageTransfers(2)
        val unblock = CompletableDeferred<Unit>()
        var downloads = 0
        var cached: String? = null
        suspend fun load() = transfers.withPermit("album-a") {
            cached ?: run {
                downloads++
                unblock.await()
                "bitmap".also { cached = it }
            }
        }
        val thumbnail = async(start = CoroutineStart.UNDISPATCHED) { load() }
        val page = async(start = CoroutineStart.UNDISPATCHED) { load() }
        val next = async(start = CoroutineStart.UNDISPATCHED) { transfers.withPermit("album-b") { true } }
        assertTrue(next.isCompleted)
        unblock.complete(Unit)
        assertEquals(thumbnail.await(), page.await())
        assertEquals(1, downloads)
    }

    @Test fun canceledRequestsReleaseTheKeyAndTheGlobalPermit() = runBlocking {
        val transfers = ImageTransfers(1)
        val first = launch(start = CoroutineStart.UNDISPATCHED) { transfers.withPermit("a") { awaitCancellation() } }
        val stale = launch(start = CoroutineStart.UNDISPATCHED) { transfers.withPermit("a") { fail() } }
        stale.cancelAndJoin()
        first.cancelAndJoin()
        assertTrue(withTimeout(2000L) { transfers.withPermit("a") { true } })
    }
}
