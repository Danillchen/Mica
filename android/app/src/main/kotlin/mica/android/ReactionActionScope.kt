package mica.android

/** The locally observed session in which an explicit reaction was admitted. */
internal data class ReactionActionScope(
    val accountId: String?,
    val sessionEpoch: Long,
    val resetGeneration: Long
) {
    // History may be unloaded or another chat may now be open. Only a known removal rules out the target.
    fun allows(current: ReactionActionScope?, knownRemoved: Boolean): Boolean = this == current && !knownRemoved
}

internal data class ReactionActionKey(val scope: ReactionActionScope, val chatId: String, val messageId: String) {
    val operationKey: String
        get() = listOf(scope.resetGeneration.toString(), scope.sessionEpoch.toString(), scope.accountId, chatId, messageId)
            .joinToString(separator = "", prefix = "reaction:") { field -> field?.let { "${it.length}:$it" } ?: "-1:" }
}

internal fun Set<ReactionActionKey>.pendingReactionIds(scope: ReactionActionScope?, chatId: String): Set<String> =
    asSequence().filter { it.scope == scope && it.chatId == chatId }.map { it.messageId }.toSet()
