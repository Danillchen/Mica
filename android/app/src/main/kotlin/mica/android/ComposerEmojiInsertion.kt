package mica.android

internal sealed interface ComposerEmojiInsertion {
    data class Applied(val text: String, val cursor: Int, val hint: ComposerEditHint) : ComposerEmojiInsertion
    data object TooLong : ComposerEmojiInsertion
    data object DraftUnavailable : ComposerEmojiInsertion
}

/** Use the active text field's UTF-16 selection, never guess a cursor for a stale field. */
internal fun insertComposerEmoji(
    draft: String,
    fieldText: String,
    selectionStart: Int,
    selectionEnd: Int,
    emoji: String
): ComposerEmojiInsertion {
    if (draft != fieldText || emoji.isEmpty()) return ComposerEmojiInsertion.DraftUnavailable

    val start = minOf(selectionStart, selectionEnd)
    val end = maxOf(selectionStart, selectionEnd)
    fun splitsSurrogate(index: Int) = index in 1 until draft.length &&
        draft[index - 1].isHighSurrogate() && draft[index].isLowSurrogate()
    if (start < 0 || end > draft.length || splitsSurrogate(start) || splitsSurrogate(end)) {
        return ComposerEmojiInsertion.DraftUnavailable
    }
    // This is the editor limit. The UTF-8 byte limit belongs to sending, not insertion.
    if (emoji.length > 4096 - (draft.length - (end - start))) return ComposerEmojiInsertion.TooLong

    val hint = checkNotNull(ComposerEditHint.replacing(draft, start, end))
    return ComposerEmojiInsertion.Applied(draft.replaceRange(start, end, emoji), start + emoji.length, hint)
}
