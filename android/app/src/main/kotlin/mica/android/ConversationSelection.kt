package mica.android

import java.math.BigInteger

internal data class ConversationSelection<T>(
    val retainedIds: Set<String>,
    val visibleIds: Set<String>,
    val visible: List<T>
) {
    fun completeActionTargets(requestedIds: Set<String>): List<T>? =
        visible.takeIf { requestedIds.isNotEmpty() && visibleIds == requestedIds }
}

/** Missing rows during a refresh are unknown; a tombstone is known removed even during refresh. */
internal fun <T> resolveConversationSelection(
    selectedIds: Set<String>,
    timeline: List<T>,
    confirmed: Boolean,
    idOf: (T) -> String,
    isRemoved: (T) -> Boolean
): ConversationSelection<T> {
    if (selectedIds.isEmpty()) return ConversationSelection(selectedIds, emptySet(), emptyList())
    val visible = linkedMapOf<String, T>()
    val removedIds = mutableSetOf<String>()
    for (row in timeline) {
        val id = idOf(row)
        if (id !in selectedIds) continue
        if (isRemoved(row)) {
            removedIds.add(id)
            visible.remove(id)
        } else if (id !in removedIds) visible[id] = row
    }
    val visibleIds = visible.keys.toSet()
    return ConversationSelection(
        if (confirmed) visibleIds else selectedIds - removedIds,
        visibleIds,
        visible.values.toList()
    )
}

internal data class ConversationDeleteScope(
    val chatId: String,
    val opening: Long,
    val accountId: String?,
    val sessionEpoch: Long,
    val accountLifetime: Long
) {
    fun sameSession(accountId: String?, sessionEpoch: Long, accountLifetime: Long): Boolean =
        this.accountId == accountId && this.sessionEpoch == sessionEpoch && this.accountLifetime == accountLifetime
}

/** Freeze the scope and original IDs when the dialog is opened, not when it is confirmed. */
internal class ConversationDeletePrompt private constructor(val scope: ConversationDeleteScope, ids: List<String>) {
    val messageIds = ids.toList()
    val idSet = messageIds.toSet()

    fun canConfirm(current: ConversationDeleteScope?): Boolean = current == scope

    // A render can temporarily lack an exact snapshot. It must not enable confirmation or rebind the prompt.
    fun isObsolete(current: ConversationDeleteScope?): Boolean = current != null && current != scope

    fun confirm(current: ConversationDeleteScope?, forEveryone: Boolean): ConfirmedConversationDelete? =
        if (canConfirm(current)) ConfirmedConversationDelete(scope, messageIds, forEveryone) else null

    companion object {
        fun open(scope: ConversationDeleteScope?, ids: List<String>): ConversationDeletePrompt? =
            if (scope == null || ids.isEmpty() || ids.size != ids.toSet().size) null
            else ConversationDeletePrompt(scope, ids)
    }
}

/** A confirmed deletion is immutable and all-or-nothing, including when revalidated at dispatch. */
internal class ConfirmedConversationDelete(
    val scope: ConversationDeleteScope,
    ids: List<String>,
    val forEveryone: Boolean
) {
    val messageIds = ids.toList()
    private val idSet = messageIds.toSet()
    val numericIds: List<BigInteger>? = parseIds()

    private fun parseIds(): List<BigInteger>? {
        if (messageIds.isEmpty() || idSet.size != messageIds.size) return null
        return messageIds.map { id -> id.toBigIntegerOrNull()?.takeIf { it.signum() > 0 && it.toString() == id } ?: return null }
    }

    operator fun contains(messageId: String): Boolean = messageId in idSet

    fun <T : Any> resolve(
        current: ConversationDeleteScope,
        timeline: List<T>,
        idOf: (T) -> String,
        isRemoved: (T) -> Boolean,
        hasObservedRemoval: (String) -> Boolean,
        canDelete: (T, forEveryone: Boolean) -> Boolean
    ): List<T>? {
        if (current != scope || numericIds == null) return null
        val fresh = mutableMapOf<String, T>()
        for (row in timeline) {
            val id = idOf(row)
            if (id !in idSet) continue
            if (id in fresh || isRemoved(row) || !canDelete(row, forEveryone)) return null
            fresh[id] = row
        }
        if (fresh.size != messageIds.size || messageIds.any(hasObservedRemoval)) return null
        return messageIds.map(fresh::getValue)
    }
}
