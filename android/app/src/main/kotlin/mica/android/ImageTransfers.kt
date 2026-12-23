package mica.android

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * A thumbnail, pager and save action can need the same image simultaneously. Serialize those
 * callers before acquiring a download slot, so a waiter can reuse the first caller’s cache entry.
 * Entries exist only for the lifetime of active requests, including canceled waiters.
 */
internal class ImageTransfers(maxConcurrent: Int) {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val slots = Semaphore(maxConcurrent)
    private val active = mutableMapOf<String, Entry>()

    suspend fun <T> withPermit(url: String, load: suspend () -> T): T {
        val entry = synchronized(active) { active.getOrPut(url) { Entry() }.also { it.users++ } }
        try {
            return entry.mutex.withLock { slots.withPermit { load() } }
        } finally {
            synchronized(active) { if (--entry.users == 0) active.remove(url) }
        }
    }
}
