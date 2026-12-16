package mica.android

internal fun refreshedConversation(
    current: ConversationState,
    chat: Chat,
    messages: List<ConversationMessage>,
    confirmedClientId: Long?,
    acknowledgedByHistory: Boolean = false
): ConversationState {
    fun available(target: ConversationMessage?) =
        target?.let { selected -> messages.firstOrNull { it.id == selected.id && !it.removed } }
    val editing = available(current.editing)
    val confirmed = acknowledgedByHistory || confirmedClientId != null && messages.any {
        it.outgoing && !it.removed && it.clientId == confirmedClientId
    }
    return current.copy(
        chat = chat, status = ConversationStatus.Ready, messages = messages, error = null,
        loadingOlder = false, olderError = false,
        editing = editing, reply = if (confirmed) null else available(current.reply),
        sendUnconfirmed = current.sendUnconfirmed && !confirmed,
        sendError = if (confirmed) null else current.sendError
    )
}

internal fun historyBefore(messages: List<ConversationMessage>, before: Long): Long? =
    messages.mapNotNull { it.time }.filter { it > 0 && it < before }.minOrNull()

/** Keep local edits and tombstones while using the refreshed reaction and poll counts. */
internal fun refreshExtras(current: List<ConversationMessage>, fetched: List<ConversationMessage>): List<ConversationMessage> {
    val snapshot = fetched.associateBy { it.id }
    return current.map { message ->
        val fresh = snapshot[message.id]
        if (message.removed || fresh == null || fresh.removed) message else message.copy(
            extras = message.extras.copy(reactions = fresh.extras.reactions, poll = fresh.extras.poll ?: message.extras.poll)
        )
    }
}
