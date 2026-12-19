package mica.android

/** Process-local, opt-in retention of validated original bytes from completed viewer loads. */
internal class CompletedPhotoOriginals(private val budgetBytes: Int = 16_000_000) {
    init { require(budgetBytes > 0) }

    private val entries = LinkedHashMap<String, ByteArray>(16, 0.75f, true)
    private var usedBytes = 0
    private var enabled = false
    private var generation = 0L

    @Synchronized
    fun setEnabled(next: Boolean) {
        if (enabled == next) return
        enabled = next
        clear()
    }

    @Synchronized
    fun clear() {
        generation++
        entries.clear()
        usedBytes = 0
    }

    @Synchronized
    fun begin(): Long? = generation.takeIf { enabled }

    @Synchronized
    fun complete(token: Long, url: String, bytes: ByteArray): Boolean {
        if (!enabled || generation != token ||
            bytes.isEmpty() || bytes.size >= 10_000_000 || bytes.size > budgetBytes
        ) return false
        entries.remove(url)?.let { usedBytes -= it.size }
        val oldest = entries.entries.iterator()
        while (usedBytes > budgetBytes - bytes.size && oldest.hasNext()) {
            usedBytes -= oldest.next().value.size
            oldest.remove()
        }
        entries[url] = bytes.copyOf()
        usedBytes += bytes.size
        return true
    }

    @Synchronized
    fun get(url: String): ByteArray? = if (enabled) entries[url]?.copyOf() else null
}
