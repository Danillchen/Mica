package mica.android

internal object ConversationMerge {

    fun merge(
        current: List<ConversationMessage>,
        incoming: List<ConversationMessage>
    ): List<ConversationMessage> {

        if (incoming.isEmpty()) return current

        val messages =
            LinkedHashMap<String, ConversationMessage>()

        current.forEach { message ->
            messages[message.id] = message
        }

        incoming.forEach { message ->
            messages[message.id] = reconcile(messages[message.id], message)
        }

        return messages.values.sortedWith(
            compareBy<ConversationMessage> {
                it.time ?: Long.MIN_VALUE
            }.thenBy {
                it.id.toBigInteger()
            }
        )
    }

    fun reconcile(current: ConversationMessage?, incoming: ConversationMessage): ConversationMessage {
        if (current == null) return incoming
        if (current.removed) return current
        if (incoming.removed) return current.copy(
            text = null, removed = true, attachments = emptyList(),
            hasAttachments = false, link = null, partial = false, extras = mica.network.MessageExtras()
        )
        if (!incoming.edited) {
            return if (current.partial && current.edited) reconcile(incoming, current) else current
        }
        val previous = current.revision
        val revision = incoming.revision
        if (previous != null && (revision == null || revision < previous)) return current
        return if (incoming.partial) current.copy(
            text = if (incoming.preservesText) current.text else incoming.text,
            extras = if (incoming.preservesText) current.extras else current.extras.copy(marks = incoming.extras.marks),
            edited = true,
            revision = revision ?: previous,
            partial = current.partial,
            preservesText = current.partial && current.preservesText && incoming.preservesText
        ) else incoming
    }
}
