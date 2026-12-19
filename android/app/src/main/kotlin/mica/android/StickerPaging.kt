package mica.android

/** Tracks the IDs addressed by an asset request, not the number of items the catalog returns. */
internal class StickerPageCursor(private val pageSize: Int) {
    init { require(pageSize > 0) }

    class Attempt internal constructor(val start: Int, val ids: List<Long>)

    var acceptedCount: Int = 0
        private set
    private var active: Attempt? = null
    private var failed: Attempt? = null

    fun hasMore(ids: List<Long>): Boolean = acceptedCount < ids.size

    fun begin(ids: List<Long>): Attempt? {
        if (active != null) return null
        val attempt = failed?.let { Attempt(it.start, it.ids) } ?: run {
            if (!hasMore(ids)) return null
            val end = acceptedCount + minOf(pageSize, ids.size - acceptedCount)
            Attempt(acceptedCount, ids.subList(acceptedCount, end).toList())
        }
        active = attempt
        return attempt
    }

    fun complete(attempt: Attempt): Boolean {
        if (active !== attempt) return false
        acceptedCount = attempt.start + attempt.ids.size
        active = null
        failed = null
        return true
    }

    fun fail(attempt: Attempt): Boolean {
        if (active !== attempt) return false
        active = null
        failed = attempt
        return true
    }

    /** Invalidate pending callbacks when leaving and reopening a pack, even if its ID is the same. */
    fun reset() {
        active = null
        failed = null
        acceptedCount = 0
    }
}

/** Don't repeat a completed marker, and keep only a bounded chain per picker opening. */
internal class StickerPackMarkers(private val maxPages: Int = 256) {
    init { require(maxPages > 0) }

    private val seen = mutableSetOf<Long>()

    fun afterPage(requested: Long, next: Long?): Long? {
        if (seen.size < maxPages) seen.add(requested)
        return next?.takeIf { seen.size < maxPages && it !in seen }
    }
}
