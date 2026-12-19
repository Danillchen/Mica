package mica.android

/** Half-open UTF-16 offsets, as in the draft field and its marks. */
internal data class ComposerStyleSpan(val start: Int, val end: Int)

internal fun composerStyleSpansAfterClear(
    type: String,
    from: Int,
    end: Int,
    selectionStart: Int,
    selectionEnd: Int
): List<ComposerStyleSpan> {
    val start = minOf(selectionStart, selectionEnd)
    val stop = maxOf(selectionStart, selectionEnd)
    if (start == stop || end <= start || from >= stop) return listOf(ComposerStyleSpan(from, end))
    // A mention associates one whole label with a member. Its fragments must never keep that association.
    if (type == "USER_MENTION") return emptyList()
    return buildList {
        if (from < start) add(ComposerStyleSpan(from, start))
        if (end > stop) add(ComposerStyleSpan(stop, end))
    }
}
