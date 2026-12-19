package mica.android

import java.util.concurrent.atomic.AtomicReference

/** Reconnects do not change the local opening; another account, chat or opening never inherits the prompt. */
internal data class ForwardSourceScope(val chatId: String, val opening: Long, val accountId: String?) {
    fun canConfirm(current: ForwardSourceScope?, connectionReady: Boolean): Boolean = current == this && connectionReady
}

internal class ForwardMessagePrompt private constructor(val source: ForwardSourceScope, ids: Set<String>) {
    val messageIds = ids.toSet()

    companion object {
        fun open(source: ForwardSourceScope, ids: Set<String>): ForwardMessagePrompt? =
            if (ids.isEmpty()) null else ForwardMessagePrompt(source, ids)
    }
}

internal enum class ForwardDispatchPhase {
    Queued, Attempted, NotAttempted, Cancelled;

    val blocksConfirmation: Boolean get() = this == Queued || this == Attempted
}

/** Queue admission and any actual request attempt are different. Only the first transition wins. */
internal class ForwardDispatchAttempt(ids: Set<String>, private val onPhaseChanged: (ForwardDispatchPhase) -> Unit = {}) {
    private val originalIds = ids.toSet()
    private val current = AtomicReference(ForwardDispatchPhase.Queued)
    val phase: ForwardDispatchPhase get() = current.get()

    fun allowsNext(id: String, hasObservedRemoval: (String) -> Boolean): Boolean {
        if (id !in originalIds) return false
        return when (phase) {
            ForwardDispatchPhase.Queued -> originalIds.none(hasObservedRemoval)
            ForwardDispatchPhase.Attempted -> !hasObservedRemoval(id)
            ForwardDispatchPhase.NotAttempted, ForwardDispatchPhase.Cancelled -> false
        }
    }

    fun markDispatchAttempt(): Boolean = transition(ForwardDispatchPhase.Attempted) || phase == ForwardDispatchPhase.Attempted
    fun finishWithoutAttempt(): Boolean = transition(ForwardDispatchPhase.NotAttempted)
    fun cancelIfQueued(): Boolean = transition(ForwardDispatchPhase.Cancelled)

    private fun transition(next: ForwardDispatchPhase): Boolean {
        if (!current.compareAndSet(ForwardDispatchPhase.Queued, next)) return false
        onPhaseChanged(next)
        return true
    }
}

/** A highlighted ID is only a choice; confirmation must resolve it in the current roster. */
internal data class ForwardRecipientSelection(val id: String? = null) {
    data class Resolution<T : Any>(val selection: ForwardRecipientSelection, val recipient: T?)

    fun <T : Any> resolve(
        current: List<T>,
        idOf: (T) -> String,
        canWrite: (T) -> Boolean
    ): Resolution<T> {
        val selected = id ?: return Resolution(this, null)
        val recipient = current.singleOrNull { idOf(it) == selected }?.takeIf(canWrite)
        return Resolution(if (recipient == null) ForwardRecipientSelection() else this, recipient)
    }
}
