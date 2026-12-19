package mica.android

import java.text.Normalizer

/** Local title search: every word must match, without changing the order supplied by the list. */
internal class ChatListQuery(query: String) {
    private val terms = words(normalize(query))
    val isEmpty: Boolean get() = terms.isEmpty()

    fun matchesTitle(title: String): Boolean {
        if (isEmpty) return true
        val normalized = normalize(title)
        return terms.all { it in normalized }
    }

    private companion object {
        fun normalize(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFC).lowercase().replace('ё', 'е')

        fun words(text: String): List<String> = buildList {
            var start = 0
            for (index in text.indices) {
                if (!text[index].isWhitespace()) continue
                if (start < index) add(text.substring(start, index))
                start = index + 1
            }
            if (start < text.length) add(text.substring(start))
        }
    }
}
