package mica.android

/** Local UI identity only, changing when the user leaves this conversation or reply composer. */
internal data class DeliveryDialogScope(
    val processId: String,
    val accountId: String?,
    val chatId: String,
    val conversationInstance: Long,
    val replyId: String?
) {
    val canRestore: Boolean get() = !accountId.isNullOrBlank() && processId.isNotBlank() && chatId.isNotBlank() &&
        conversationInstance > 0

    fun savedIdentity(): List<String>? {
        if (!canRestore) return null
        return listOf("delivery-options-v1", processId, checkNotNull(accountId), chatId, conversationInstance.toString(),
            replyId?.let { "reply:$it" } ?: "new-message")
    }
}

/** Unsubmitted options. Restore only a genuinely open dialog, never a send request. */
@ConsistentCopyVisibility
internal data class DeliveryDialogDraft private constructor(
    val isOpen: Boolean,
    val scheduledAt: Long?,
    val silent: Boolean
) {
    fun withTime(time: Long): DeliveryDialogDraft = if (isOpen) copy(scheduledAt = time) else this
    fun toggleSilent(): DeliveryDialogDraft = if (isOpen) copy(silent = !silent) else this

    fun save(scope: DeliveryDialogScope): List<String> {
        if (!isOpen) return emptyList()
        val identity = scope.savedIdentity() ?: return emptyList()
        return identity + listOf(scheduledAt?.toString().orEmpty(), if (silent) "silent" else "normal")
    }

    companion object {
        val Closed = DeliveryDialogDraft(false, null, false)
        fun open() = DeliveryDialogDraft(true, null, false)

        fun restore(scope: DeliveryDialogScope, saved: List<String>): DeliveryDialogDraft? {
            val identity = scope.savedIdentity() ?: return null
            if (saved.size != identity.size + 2 || saved.take(identity.size) != identity) return null
            val time = saved[identity.size].let { if (it.isEmpty()) null else it.toLongOrNull() ?: return null }
            val silent = when (saved.last()) {
                "silent" -> true
                "normal" -> false
                else -> return null
            }
            return DeliveryDialogDraft(true, time, silent)
        }
    }
}
