package mica.android

/** The exact local reply target, independent of temporary gaps in the loaded timeline. */
internal data class ReplyTargetIntent(val chatId: String, val messageId: String) {
    fun retainAfterRemoval(removed: ReplyTargetIntent): ReplyTargetIntent? = takeUnless { it == removed }
}

internal enum class ReplyDispatchDecision { Unquoted, Reply, TargetRemoved, ScopeChanged }

/** A captured reply can be refused, but it never becomes a new, unquoted message by fallback. */
internal fun replyDispatchDecision(
    requested: ReplyTargetIntent?,
    activeChatId: String?,
    activeReplyId: String?,
    confirmedRemoved: (ReplyTargetIntent) -> Boolean
): ReplyDispatchDecision = when {
    requested == null -> ReplyDispatchDecision.Unquoted
    requested.chatId != activeChatId -> ReplyDispatchDecision.ScopeChanged
    confirmedRemoved(requested) -> ReplyDispatchDecision.TargetRemoved
    requested.messageId != activeReplyId -> ReplyDispatchDecision.ScopeChanged
    else -> ReplyDispatchDecision.Reply
}
