package mica.android

internal data class ConversationPollDraftAccount(val id: String, val lifetime: Long)

/** Generation fences callbacks from an editor belonging to an earlier opening of the chat. */
internal data class ConversationPollDraftTarget(
    val account: ConversationPollDraftAccount,
    val chatId: String,
    val conversationGeneration: Long
)

/** Unsaved poll text only; this snapshot has no disk or saved-instance serialization. */
internal class ConversationPollDraftStore(
    val account: ConversationPollDraftAccount? = null,
    private val drafts: Map<String, PollDraft> = emptyMap()
) {
    fun draftFor(target: ConversationPollDraftTarget): PollDraft? =
        drafts[target.chatId].takeIf { target.account == account }

    fun update(
        target: ConversationPollDraftTarget,
        active: ConversationPollDraftTarget?,
        submission: PollSubmission,
        change: (PollDraft) -> PollDraft
    ): ConversationPollDraftStore? {
        if (target != active || target.account != account || submission.locksDraft) return null
        val next = change(drafts[target.chatId] ?: EMPTY)
        if (!next.hasEdits) return remove(target.chatId)
        if (next == drafts[target.chatId]) return this
        return ConversationPollDraftStore(account, drafts + (target.chatId to next))
    }

    fun discard(
        target: ConversationPollDraftTarget,
        active: ConversationPollDraftTarget?,
        submission: PollSubmission
    ): ConversationPollDraftStore? = update(target, active, submission) { EMPTY }

    /** Acknowledgement can arrive after this chat has left the screen. */
    fun accepted(targetAccount: ConversationPollDraftAccount, chatId: String): ConversationPollDraftStore =
        if (targetAccount == account) remove(chatId) else this

    private fun remove(chatId: String): ConversationPollDraftStore =
        if (chatId in drafts) ConversationPollDraftStore(account, drafts - chatId) else this

    private companion object { val EMPTY = PollDraft() }
}
