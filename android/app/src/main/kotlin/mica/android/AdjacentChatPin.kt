package mica.android

/** Reorder the visible pins without shifting stored slots for chats absent from this list. */
internal fun moveAdjacentChatPin(
    order: List<String>,
    visibleIds: Set<String>,
    id: String,
    delta: Int
): List<String>? {
    if (delta != -1 && delta != 1) return null
    val visible = order.filter { it in visibleIds }
    val index = visible.indexOf(id)
    if (index < 0) return null
    val neighbor = visible.getOrNull(index + delta) ?: return null
    val from = order.indexOf(id)
    val to = order.indexOf(neighbor)
    return order.toMutableList().apply {
        this[from] = neighbor
        this[to] = id
    }
}
