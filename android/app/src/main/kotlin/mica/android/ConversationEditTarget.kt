package mica.android

/** A rendered composer action cannot change from saving an edit to sending an ordinary draft. */
internal data class ConversationComposerScope(
    val chatId: String,
    val generation: Long,
    val editId: String?,
    val editOpening: Long? = null
) {
    fun matches(currentChatId: String, currentGeneration: Long, currentEditId: String?, currentEditOpening: Long?): Boolean =
        chatId == currentChatId && generation == currentGeneration && editId == currentEditId &&
            editOpening == currentEditOpening && (editId == null) == (editOpening == null)
}

internal sealed interface EditAcknowledgementRevision {
    data class Apply(val revision: Long?) : EditAcknowledgementRevision
    data object PreserveCanonical : EditAcknowledgementRevision
}

internal fun editAcknowledgementRevision(
    dispatchedRevision: Long?,
    canonicalRevision: Long?,
    acknowledgedRevision: Long?,
    canonicalContentChanged: Boolean,
    bufferedMutationChanged: Boolean = false
): EditAcknowledgementRevision {
    if (acknowledgedRevision != null) {
        if (canonicalRevision != null && acknowledgedRevision < canonicalRevision ||
            dispatchedRevision != null && acknowledgedRevision < dispatchedRevision) {
            return EditAcknowledgementRevision.PreserveCanonical
        }
        return EditAcknowledgementRevision.Apply(acknowledgedRevision)
    }
    if (canonicalContentChanged || bufferedMutationChanged || canonicalRevision != null &&
        (dispatchedRevision == null || canonicalRevision > dispatchedRevision)) {
        return EditAcknowledgementRevision.PreserveCanonical
    }
    // An unversioned acknowledgement can inherit only the revision observed at dispatch.
    return EditAcknowledgementRevision.Apply(dispatchedRevision)
}

internal fun <T : Any> resolveLiveEditMessage(
    messageId: String,
    timeline: List<T>,
    removalObserved: Boolean,
    idOf: (T) -> String,
    isRemoved: (T) -> Boolean
): T? {
    if (removalObserved) return null // The deletion may be buffered while older messages load.
    return timeline.singleOrNull { idOf(it) == messageId }?.takeUnless(isRemoved)
}

internal data class RestoredOrdinaryDraft<M>(val text: String, val marks: List<M>)

internal fun <M> restoreOrdinaryDraftForRemovedEdit(
    chatId: String,
    editId: String?,
    removedChatId: String,
    removedId: String,
    ordinaryText: String,
    ordinaryMarks: List<M>
): RestoredOrdinaryDraft<M>? =
    if (chatId == removedChatId && editId == removedId) RestoredOrdinaryDraft(ordinaryText, ordinaryMarks) else null
