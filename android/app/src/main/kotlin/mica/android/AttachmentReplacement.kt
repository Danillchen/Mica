package mica.android

/** Volatile selection awaiting confirmation. The proposal's identity is its one-time token. */
internal class AttachmentReplacement<T> {
    class Proposal<T>(
        val chatId: String,
        val type: OutgoingAttachmentType,
        val selected: List<T>,
        val existingIds: Set<String>,
        val pickerScope: AttachmentPickerScope?
    ) {
        fun canPrepare(currentPickerScope: AttachmentPickerScope?, history: AttachmentPickerHistory): Boolean {
            val scopedPicker = pickerScope ?: return history == AttachmentPickerHistory.Ready
            return AttachmentPickerRequest(scopedPicker, type).canStageLocally(currentPickerScope, type, history)
        }
    }

    private var pending: Proposal<T>? = null

    fun propose(chatId: String, type: OutgoingAttachmentType, selected: List<T>, existingIds: Set<String>,
                pickerScope: AttachmentPickerScope? = null): Boolean {
        if (pending != null || type == OutgoingAttachmentType.Voice || selected.isEmpty()) return false
        if (pickerScope != null && pickerScope.chatId != chatId) return false
        pending = Proposal(chatId, type, selected.toList(), existingIds.toSet(), pickerScope)
        return true
    }

    fun forChat(chatId: String?): Proposal<T>? = pending?.takeIf { it.chatId == chatId }

    fun discardOtherChat(chatId: String?, currentPickerScope: AttachmentPickerScope? = null) {
        if (forChat(chatId)?.takeIf { it.pickerScope == null || it.pickerScope == currentPickerScope } == null) pending = null
    }

    fun cancel(proposal: Proposal<T>) {
        if (pending === proposal) pending = null
    }

    fun confirm(proposal: Proposal<T>, chatId: String?, existingIds: Set<String>,
                currentPickerScope: AttachmentPickerScope? = null): Proposal<T>? {
        if (pending !== proposal) return null
        pending = null
        return proposal.takeIf { it.chatId == chatId && matchesAttachmentReplacement(it.existingIds, existingIds) &&
            (it.pickerScope == null || it.pickerScope == currentPickerScope) }
    }
}

internal fun matchesAttachmentReplacement(expectedIds: Set<String>?, currentIds: Set<String>): Boolean =
    !expectedIds.isNullOrEmpty() && expectedIds == currentIds
