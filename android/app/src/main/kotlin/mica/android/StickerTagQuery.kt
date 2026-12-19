package mica.android

import java.text.Normalizer

/** Match local sticker tags, regardless of optional text/emoji presentation selectors. */
internal class StickerTagQuery(query: String) {
    private val term = comparableTag(query).trim()
    val isActive: Boolean get() = term.isNotEmpty()
    // Optional presentation selectors, canonical composition and surrounding spaces do
    // not make a new grid. Other changes can move the set of displayed items.
    val viewportKey: String get() = term

    fun matches(tags: List<String>): Boolean =
        !isActive || tags.any { comparableTag(it).contains(term, ignoreCase = true) }

    private fun comparableTag(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFC)
            .replace("\uFE0E", "")
            .replace("\uFE0F", "")
}

internal enum class StickerPickerBack {
    ClosePreview,
    ClearQuery,
    Dismiss
}

internal fun stickerPickerBack(hasPreview: Boolean, emoji: Boolean, hasQuery: Boolean): StickerPickerBack =
    when {
        hasPreview -> StickerPickerBack.ClosePreview
        !emoji && hasQuery -> StickerPickerBack.ClearQuery
        else -> StickerPickerBack.Dismiss
    }

/** Do not leave an unmatched UTF-16 high surrogate when truncating a pasted emoji. */
internal fun limitStickerQuery(query: String): String = query.take(64).dropLastWhile { it.isHighSurrogate() }
