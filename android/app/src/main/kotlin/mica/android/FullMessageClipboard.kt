package mica.android

internal data class FullMessageClipboardLink(val from: Int, val end: Int, val url: String)

internal data class FullMessageClipboardSource(val text: String, val links: List<FullMessageClipboardLink>)

internal data class FullMessageClipboard(
    val plainText: String,
    val htmlText: String?,
    /** Accepted absolute UTF-16 ranges in [plainText], identical to the HTML links. */
    val links: List<FullMessageClipboardLink> = emptyList()
)

private const val MAX_RICH_CLIPBOARD_CHARS = 64 * 1024

/** Keep the exact existing plain payload, and add an HTML alternative for explicit web links only. */
internal fun fullMessageClipboard(
    messages: List<FullMessageClipboardSource>,
    validWebLink: (String) -> Boolean
): FullMessageClipboard? {
    val sources = messages.filter { it.text.isNotBlank() }
    if (sources.isEmpty()) return null
    val plain = sources.joinToString("\n") { it.text }
    // Do not increase the clipboard payload of very large selections by attaching a second representation.
    val plainOnly = FullMessageClipboard(plain, null)
    if (plain.length > MAX_RICH_CLIPBOARD_CHARS || sources.none { it.links.isNotEmpty() }) return plainOnly

    val links = mutableListOf<FullMessageClipboardLink>()
    val html = buildString {
        append("<div style=\"white-space: pre-wrap;\">")
        var sourceOffset = 0
        for ((index, source) in sources.withIndex()) {
            if (index > 0) append("<br>")
            val approvedLinks = source.links.filter { link ->
                link.from >= 0 && link.from < link.end && link.end <= source.text.length &&
                    !source.text[link.from].isLowSurrogate() && !source.text[link.end - 1].isHighSurrogate() &&
                    link.url.length <= 2048 && (link.url.startsWith("https://", ignoreCase = true) ||
                    link.url.startsWith("http://", ignoreCase = true)) && validWebLink(link.url)
            }.sortedBy { it.from }
            var before = 0
            for (link in approvedLinks) {
                if (link.from < before) continue // Do not nest or split overlapping anchors.
                appendClipboardEscaped(source.text, before, link.from)
                append("<a href=\"")
                appendClipboardEscaped(link.url, 0, link.url.length, attribute = true)
                append("\">")
                appendClipboardEscaped(source.text, link.from, link.end)
                append("</a>")
                if (length > MAX_RICH_CLIPBOARD_CHARS) return plainOnly
                before = link.end
                links.add(link.copy(from = sourceOffset + link.from, end = sourceOffset + link.end))
            }
            appendClipboardEscaped(source.text, before, source.text.length)
            if (length > MAX_RICH_CLIPBOARD_CHARS) return plainOnly
            sourceOffset += source.text.length + 1 // The separator in the exact joined plain text.
        }
        append("</div>")
    }
    return if (links.isNotEmpty() && html.length <= MAX_RICH_CLIPBOARD_CHARS) FullMessageClipboard(plain, html, links)
    else plainOnly
}

private fun StringBuilder.appendClipboardEscaped(value: String, from: Int, end: Int, attribute: Boolean = false) {
    for (index in from until end) when (val char = value[index]) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&#39;")
        '\r' -> if (attribute) append("&#13;") else if (value.getOrNull(index + 1) != '\n') append("<br>")
        '\n' -> if (attribute) append("&#10;") else append("<br>")
        else -> append(char)
    }
}
