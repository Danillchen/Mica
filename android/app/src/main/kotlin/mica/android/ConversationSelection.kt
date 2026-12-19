package mica.android

internal data class ConversationSelection<T>(
    val retainedIds: Set<String>,
    val visibleIds: Set<String>,
    val visible: List<T>
) {
    fun completeActionTargets(requestedIds: Set<String>): List<T>? =
        visible.takeIf { requestedIds.isNotEmpty() && visibleIds == requestedIds }
}

/** Missing rows during a refresh are unknown; a tombstone is known removed even during refresh. */
internal fun <T> resolveConversationSelection(
    selectedIds: Set<String>,
    timeline: List<T>,
    confirmed: Boolean,
    idOf: (T) -> String,
    isRemoved: (T) -> Boolean
): ConversationSelection<T> {
    if (selectedIds.isEmpty()) return ConversationSelection(selectedIds, emptySet(), emptyList())
    val visible = linkedMapOf<String, T>()
    val removedIds = mutableSetOf<String>()
    for (row in timeline) {
        val id = idOf(row)
        if (id !in selectedIds) continue
        if (isRemoved(row)) {
            removedIds.add(id)
            visible.remove(id)
        } else if (id !in removedIds) visible[id] = row
    }
    val visibleIds = visible.keys.toSet()
    return ConversationSelection(
        if (confirmed) visibleIds else selectedIds - removedIds,
        visibleIds,
        visible.values.toList()
    )
}
