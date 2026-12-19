package mica.android

/** Local presentation facts for the current chat; absence is not evidence that a hit was deleted. */
@ConsistentCopyVisibility
internal data class MessageLookupAvailability private constructor(
    private val knownRemovedIds: Set<String>,
    private val liveLoadedIds: Set<String>
) {
    fun canDisplay(id: String): Boolean = id !in knownRemovedIds

    fun canJump(id: String): Boolean = id in liveLoadedIds

    fun <T> merge(local: List<T>, cached: List<T>, idOf: (T) -> String): List<T> = buildList {
        val seen = hashSetOf<String>()
        fun include(hit: T) {
            val id = idOf(hit)
            if (canDisplay(id) && seen.add(id)) add(hit)
        }
        local.forEach(::include)
        cached.forEach(::include)
    }

    companion object {
        fun <T> from(
            timeline: List<T>,
            archivedIds: Set<String>,
            idOf: (T) -> String,
            isRemoved: (T) -> Boolean
        ): MessageLookupAvailability {
            val removed = archivedIds.toMutableSet()
            val loaded = hashSetOf<String>()
            for (row in timeline) {
                val id = idOf(row)
                if (isRemoved(row)) removed.add(id) else loaded.add(id)
            }
            return MessageLookupAvailability(removed, loaded - removed)
        }
    }
}
