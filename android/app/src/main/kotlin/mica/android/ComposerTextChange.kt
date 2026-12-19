package mica.android

/** A candidate source range from the editor, expressed in the same UTF-16 offsets as the text. */
internal class ComposerEditHint private constructor(
    private val source: String,
    val start: Int,
    val end: Int
) {
    private fun replacementEnd(newText: String) = newText.length - (source.length - end)

    fun matches(oldText: String, newText: String): Boolean {
        if (source != oldText) return false
        val newEnd = replacementEnd(newText)
        return newEnd >= start && newText.regionMatches(0, source, 0, start) &&
            newText.regionMatches(newEnd, source, end, source.length - end)
    }

    companion object {
        fun replacing(source: String, start: Int, end: Int): ComposerEditHint? =
            if (start in 0..end && end <= source.length) ComposerEditHint(source, start, end) else null

        fun fromField(
            source: String, next: String,
            beforeStart: Int, beforeEnd: Int, afterStart: Int, afterEnd: Int
        ): ComposerEditHint? {
            if (source == next) return null
            val start = minOf(beforeStart, beforeEnd)
            val end = maxOf(beforeStart, beforeEnd)
            val delta = next.length - source.length

            val candidate = when {
                start < end -> replacing(source, start, end)
                afterStart != afterEnd -> null
                delta >= 0 && afterEnd == start + delta -> replacing(source, start, start)
                delta < 0 && afterEnd == start -> replacing(source, start, start - delta) // Forward delete.
                delta < 0 && afterEnd == start + delta -> replacing(source, afterEnd, start) // Backspace.
                else -> null
            } ?: return null

            if (!candidate.matches(source, next)) return null
            val insertedEnd = candidate.replacementEnd(next)
            // Do not guess for IMEs which rewrote a different portion of the text.
            val atEnd = afterStart == insertedEnd && afterEnd == insertedEnd
            val selectsReplacement = minOf(afterStart, afterEnd) == candidate.start &&
                maxOf(afterStart, afterEnd) == insertedEnd
            return candidate.takeIf { atEnd || selectsReplacement }
        }
    }
}

internal data class ComposerTextChange(val start: Int, val end: Int, val delta: Int) {
    data class Range(val start: Int, val end: Int)

    fun moveRange(from: Int, to: Int, discardOnOverlap: Boolean): Range? = when {
        to <= start -> Range(from, to)
        from >= end -> Range(from + delta, to + delta)
        discardOnOverlap || (from >= start && to <= end) -> null
        else -> {
            val left = minOf(from, start)
            val right = if (to > end) to + delta else start
            Range(left, right).takeIf { right > left }
        }
    }

    companion object {
        fun between(old: String, new: String, hint: ComposerEditHint? = null): ComposerTextChange {
            val delta = new.length - old.length
            if (hint != null && hint.matches(old, new)) {
                return ComposerTextChange(hint.start, hint.end, delta)
            }
            val start = old.commonPrefixWith(new).length
            val suffix = old.drop(start).commonSuffixWith(new.drop(start)).length
            return ComposerTextChange(start, old.length - suffix, delta)
        }
    }
}
