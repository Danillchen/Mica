package mica.android

@ConsistentCopyVisibility
internal data class MessageLookupCanonical<T> private constructor(val body: String?, val display: T) {
    companion object {
        /** Null text is authoritative only on a complete ordinary row that does not preserve prior text. */
        fun <T> fromLoadedBody(body: String?, partial: Boolean, preservesText: Boolean,
                               display: (String) -> T): MessageLookupCanonical<T>? =
            if (partial || preservesText) null else MessageLookupCanonical(body, display(messageLookupDisplayBody(body)))
    }
}

internal fun messageLookupDisplayBody(body: String?): String = body.orEmpty().ifBlank { "Вложение" }

internal fun matchesLocalMessageLookup(text: String?, query: String): Boolean {
    val needle = query.trim()
    return needle.isNotEmpty() && text?.contains(needle, ignoreCase = true) == true
}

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

    /** A cached substring match cannot bring back text that the current complete local row no longer matches. */
    fun <T> mergeNormalSearch(query: String, local: List<T>, cached: List<T>,
                              canonicalPlainText: Map<String, MessageLookupCanonical<T>>,
                              idOf: (T) -> String, rawBodyOf: (T) -> String?): List<T> {
        val refreshed = cached.mapNotNull { cachedHit ->
            val current = canonicalPlainText[idOf(cachedHit)] ?: return@mapNotNull cachedHit
            if (matchesLocalMessageLookup(rawBodyOf(cachedHit), query) &&
                !matchesLocalMessageLookup(current.body, query)) null
            else current.display // Keep broader server-only matches, without showing a stale caption or a blank label.
        }
        return merge(local, refreshed, idOf)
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
