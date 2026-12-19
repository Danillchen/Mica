package mica.android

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
