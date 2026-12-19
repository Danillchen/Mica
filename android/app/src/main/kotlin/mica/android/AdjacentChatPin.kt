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
    return moveVisibleChatPinTo(order, visibleIds, id, index + delta)
}

internal fun moveVisibleChatPinTo(
    order: List<String>,
    visibleIds: Set<String>,
    id: String,
    destination: Int
): List<String>? {
    val visible = order.filterTo(mutableListOf()) { it in visibleIds }
    val source = visible.indexOf(id)
    if (source < 0 || destination !in visible.indices || destination == source) return null
    visible.removeAt(source)
    visible.add(destination, id)
    var cursor = 0
    return order.map { if (it in visibleIds) visible[cursor++] else it }
}
