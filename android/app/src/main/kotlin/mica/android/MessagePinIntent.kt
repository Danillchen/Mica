package mica.android

internal enum class MessagePinOperation { Pin, Unpin }

/** A confirmation cannot switch message, chat, or operation after it is shown. */
internal data class MessagePinIntent(val chatId: String, val targetId: String, val operation: MessagePinOperation) {
    fun <T : Any> resolve(
        currentChatId: String,
        currentPinId: String?,
        timeline: List<T>,
        idOf: (T) -> String,
        isRemoved: (T) -> Boolean
    ): MessagePinResolution<T>? {
        if (chatId != currentChatId || chatId.isBlank() || targetId.isBlank()) return null
        if ((operation == MessagePinOperation.Unpin) != (currentPinId == targetId)) return null

        var target: T? = null
        for (row in timeline) {
            if (idOf(row) != targetId) continue
            if (isRemoved(row) || target != null) return null
            target = row
        }
        return when (operation) {
            MessagePinOperation.Pin -> target?.let { MessagePinResolution.Pin(it) }
            // The chat header can refer to an older pinned row outside the currently loaded history.
            MessagePinOperation.Unpin -> MessagePinResolution.Unpin
        }
    }
}

internal sealed interface MessagePinResolution<out T> {
    data class Pin<T>(val message: T) : MessagePinResolution<T>
    data object Unpin : MessagePinResolution<Nothing>
}
