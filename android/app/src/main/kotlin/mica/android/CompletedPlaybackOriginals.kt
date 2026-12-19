package mica.android

/** In-memory originals only. The capacity covers both finished originals and in-flight staging. */
internal class PlaybackOriginalMemory(private val budget: Int = 16_000_000) {
    init { require(budget > 0) }

    internal data class Key(val chatId: String, val mediaKey: String)
    internal data class Ticket(val key: Key, val epoch: Long)
    internal class Capture
    private class Buffer(val key: Key, val bytes: ByteArray, var written: Int = 0)

    private val ready = LinkedHashMap<Key, ByteArray>(16, 0.75f, true)
    private val staging = mutableMapOf<Capture, Buffer>()
    private var retainedBytes = 0
    private var stagingBytes = 0
    private var enabled = false
    private var epoch = 0L

    @Synchronized
    fun setEnabled(next: Boolean) {
        if (enabled == next) return
        enabled = next
        clear()
    }

    @Synchronized
    fun clear() {
        epoch++
        ready.clear()
        staging.clear()
        retainedBytes = 0
        stagingBytes = 0
    }

    @Synchronized
    fun request(chatId: String, mediaKey: String): Ticket? =
        if (enabled) Ticket(Key(chatId, mediaKey), epoch) else null

    @Synchronized
    fun begin(ticket: Ticket, expectedLength: Long): Capture? {
        if (!enabled || ticket.epoch != epoch || expectedLength !in 1L until 10_000_000L ||
            expectedLength > budget - stagingBytes
        ) return null
        val size = expectedLength.toInt()
        val oldest = ready.entries.iterator()
        while (retainedBytes > budget - stagingBytes - size && oldest.hasNext()) {
            retainedBytes -= oldest.next().value.size
            oldest.remove()
        }
        val capture = Capture()
        staging[capture] = Buffer(ticket.key, ByteArray(size))
        stagingBytes += size
        return capture
    }

    @Synchronized
    fun append(capture: Capture, bytes: ByteArray, count: Int) {
        val buffer = staging[capture] ?: return
        if (count < 0 || count > bytes.size || count > buffer.bytes.size - buffer.written) {
            cancel(capture)
            return
        }
        bytes.copyInto(buffer.bytes, buffer.written, 0, count)
        buffer.written += count
    }

    @Synchronized
    fun prepared(capture: Capture): Boolean {
        val buffer = staging.remove(capture) ?: return false
        stagingBytes -= buffer.bytes.size
        if (!enabled || buffer.written != buffer.bytes.size) return false
        ready.put(buffer.key, buffer.bytes)?.let { retainedBytes -= it.size }
        retainedBytes += buffer.bytes.size
        return true
    }

    @Synchronized
    fun cancel(capture: Capture) {
        staging.remove(capture)?.let { stagingBytes -= it.bytes.size }
    }

    @Synchronized
    fun get(chatId: String, mediaKey: String): ByteArray? =
        if (enabled) ready[Key(chatId, mediaKey)]?.copyOf() else null
}

internal object CompletedPlaybackOriginals {
    private val memory = PlaybackOriginalMemory()

    fun setEnabled(enabled: Boolean) = memory.setEnabled(enabled)
    fun clear() = memory.clear()
    fun get(chatId: String, mediaKey: String): ByteArray? = optional { memory.get(chatId, mediaKey) }
    fun request(chatId: String, mediaKey: String): PlaybackOriginalMemory.Ticket? =
        optional { memory.request(chatId, mediaKey) }
    fun begin(ticket: PlaybackOriginalMemory.Ticket, expectedLength: Long): PlaybackOriginalMemory.Capture? =
        optional { memory.begin(ticket, expectedLength) }
    fun append(capture: PlaybackOriginalMemory.Capture, bytes: ByteArray, count: Int) {
        optional { memory.append(capture, bytes, count) }
    }
    fun prepared(capture: PlaybackOriginalMemory.Capture) {
        optional { memory.prepared(capture) }
    }
    fun cancel(capture: PlaybackOriginalMemory.Capture) = memory.cancel(capture)

    private inline fun <T> optional(block: () -> T): T? = try {
        block()
    } catch (_: OutOfMemoryError) {
        clear()
        null
    }
}
