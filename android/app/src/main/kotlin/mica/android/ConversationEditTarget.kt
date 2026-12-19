package mica.android

/** A rendered composer action cannot change from saving an edit to sending an ordinary draft. */
internal data class ConversationComposerScope(val chatId: String, val generation: Long, val editId: String?) {
    fun matches(currentChatId: String, currentGeneration: Long, currentEditId: String?): Boolean =
        chatId == currentChatId && generation == currentGeneration && editId == currentEditId
}

internal fun <T : Any> resolveLiveEditMessage(
    messageId: String,
    timeline: List<T>,
    removalObserved: Boolean,
    idOf: (T) -> String,
    isRemoved: (T) -> Boolean
): T? {
    if (removalObserved) return null // The deletion may be buffered while older messages load.
    return timeline.singleOrNull { idOf(it) == messageId }?.takeUnless(isRemoved)
}

internal data class RestoredOrdinaryDraft<M>(val text: String, val marks: List<M>)

internal fun <M> restoreOrdinaryDraftForRemovedEdit(
    chatId: String,
    editId: String?,
    removedChatId: String,
    removedId: String,
    ordinaryText: String,
    ordinaryMarks: List<M>
): RestoredOrdinaryDraft<M>? =
    if (chatId == removedChatId && editId == removedId) RestoredOrdinaryDraft(ordinaryText, ordinaryMarks) else null
