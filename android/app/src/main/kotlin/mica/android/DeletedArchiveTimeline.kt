package mica.android

/** Hide any stale canonical payload for an ID whose deletion the private archive already confirmed. */
internal fun <T> redactCanonicalArchiveMatches(
    canonical: List<T>,
    confirmedIds: Set<String>,
    idOf: (T) -> String,
    tombstone: (T) -> T
): List<T> = if (confirmedIds.isEmpty()) canonical else canonical.map {
    if (idOf(it) in confirmedIds) tombstone(it) else it
}

/** Merge presentation-only tombstones into an already newest-first canonical history. */
internal fun <T> mergeDeletedArchiveTimeline(
    canonical: List<T>,
    archived: List<T>,
    idOf: (T) -> String,
    timeOf: (T) -> Long?
): List<T> {
    if (archived.isEmpty()) return canonical
    val ids = canonical.mapTo(HashSet(), idOf)
    val order = compareByDescending<T> { timeOf(it) }
        .thenByDescending { idOf(it).toBigIntegerOrNull() }
        .thenByDescending(idOf)
    val additions = archived.filter { ids.add(idOf(it)) }.sortedWith(order)
    if (additions.isEmpty()) return canonical
    if (canonical.isEmpty()) return additions

    return buildList(canonical.size + additions.size) {
        var archiveIndex = 0
        canonical.forEach { liveOrDeleted ->
            while (archiveIndex < additions.size && order.compare(additions[archiveIndex], liveOrDeleted) < 0) {
                add(additions[archiveIndex++])
            }
            add(liveOrDeleted)
        }
        while (archiveIndex < additions.size) add(additions[archiveIndex++])
    }
}
