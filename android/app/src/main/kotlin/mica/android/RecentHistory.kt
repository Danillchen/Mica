package mica.android

/**
 * A short-lived preview of the last page. Never persists messages, drafts, or read status.
 * The server still supplies the authoritative page on every open.
 */
internal class RecentHistory(private val now: () -> Long = android.os.SystemClock::elapsedRealtime) {
    private data class Page(val at: Long, val messages: List<ConversationMessage>)
    private val pages = LinkedHashMap<String, Page>(12, .75f, true)
    fun remember(state: ConversationState) {
        if (state.status != ConversationStatus.Ready || state.refreshing) return
        val latest = state.messages.takeLast(20)
        if (latest.isEmpty() || latest.sumOf { it.attachments.size } > 48) {
            pages.remove(state.chat.id)
            return
        }
        pages[state.chat.id] = Page(now(), latest)
        while (pages.size > 10) pages.remove(pages.keys.first())
    }
    fun get(id: String): List<ConversationMessage> {
        val page = pages[id] ?: return emptyList()
        if (now() - page.at in 0L until 180_000L) return page.messages
        pages.remove(id)
        return emptyList()
    }
    fun clear() = pages.clear()
}

// Keep the old counters visible between history and the matching reaction page.
internal fun keepPreviewReactions(preview: List<ConversationMessage>, page: List<ConversationMessage>): List<ConversationMessage> {
    if (preview.isEmpty()) return page
    val counts = preview.filter { it.extras.reactions.counts.isNotEmpty() }.associate { it.id to it.extras.reactions }
    if (counts.isEmpty()) return page
    return page.map { row ->
        val cached = counts[row.id]
        if (row.removed || cached == null || row.extras.reactions.counts.isNotEmpty()) row
        else row.copy(extras = row.extras.copy(reactions = cached))
    }
}
