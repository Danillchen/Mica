package mica.android

/** Volatile selection awaiting confirmation. The proposal's identity is its one-time token. */
internal class AttachmentReplacement<T> {
    class Proposal<T>(
        val chatId: String,
        val type: OutgoingAttachmentType,
        val selected: List<T>,
        val existingIds: Set<String>
    )

    private var pending: Proposal<T>? = null

    fun propose(chatId: String, type: OutgoingAttachmentType, selected: List<T>, existingIds: Set<String>): Boolean {
        if (pending != null || type == OutgoingAttachmentType.Voice || selected.isEmpty()) return false
        pending = Proposal(chatId, type, selected.toList(), existingIds.toSet())
        return true
    }

    fun forChat(chatId: String?): Proposal<T>? = pending?.takeIf { it.chatId == chatId }

    fun discardOtherChat(chatId: String?) {
        if (forChat(chatId) == null) pending = null
    }

    fun cancel(proposal: Proposal<T>) {
        if (pending === proposal) pending = null
    }

    fun confirm(proposal: Proposal<T>, chatId: String?, existingIds: Set<String>): Proposal<T>? {
        if (pending !== proposal) return null
        pending = null
        return proposal.takeIf { it.chatId == chatId && it.existingIds == existingIds }
    }
}
