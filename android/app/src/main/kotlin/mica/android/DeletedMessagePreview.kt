package mica.android

/**
 * In-memory hints for text the client has already received in this session. The caller owns threading,
 * must report only confirmed removals, and must reset the instance when leaving the session.
 */
internal class DeletedMessagePreview(
    initiallyEnabled: Boolean = true,
    private val maxIncoming: Int = 128,
    private val maxPreviews: Int = 64,
    private val maxTombstones: Int = 1024,
    private val maxTextChars: Int = 4096
) {
    init {
        require(maxIncoming > 0 && maxPreviews > 0 && maxTombstones > 0 && maxTextChars > 0)
    }

    private data class MessageKey(val chatId: String, val messageId: String)

    private var enabled = initiallyEnabled
    private var acceptingNew = true
    private val liveText = LinkedHashMap<MessageKey, String>(16, .75f, true)
    private val previews = LinkedHashMap<MessageKey, String>()
    private val removed = HashSet<MessageKey>()

    fun observeLive(chatId: String, messageId: String, incoming: Boolean, text: String?) {
        if (!enabled || !acceptingNew || chatId.isBlank() || messageId.isBlank()) return
        val key = MessageKey(chatId, messageId)
        if (key in removed) return
        if (!incoming || text.isNullOrBlank()) {
            liveText.remove(key)
            return
        }
        val end = maxTextChars.coerceAtMost(text.length)
        val safeEnd = if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate())
            end - 1 else end
        val snapshot = text.substring(0, safeEnd)
        if (snapshot.isBlank()) liveText.remove(key) else {
            liveText[key] = snapshot
            liveText.trimTo(maxIncoming)
        }
    }

    /** A removal is terminal even when no earlier incoming text was retained for this key. */
    fun observeRemoval(chatId: String, messageId: String): String? {
        if (chatId.isBlank() || messageId.isBlank()) return null
        val key = MessageKey(chatId, messageId)
        if (key in removed) return previews[key].takeIf { enabled }
        if (!markTerminal(key)) return null
        if (!enabled) return null
        val snapshot = liveText.remove(key) ?: return null
        previews[key] = snapshot
        previews.trimTo(maxPreviews)
        return snapshot
    }

    /** A confirmed local discard hides the text rather than promoting it to a deleted preview. */
    fun discard(chatId: String, messageId: String) {
        if (chatId.isBlank() || messageId.isBlank()) return
        val key = MessageKey(chatId, messageId)
        liveText.remove(key)
        previews.remove(key)
        markTerminal(key)
    }

    /** Unknown and locally discarded confirmed IDs also block attachment retention on replay. */
    fun isTerminal(chatId: String, messageId: String): Boolean =
        !acceptingNew || removed.size >= maxTombstones || MessageKey(chatId, messageId) in removed

    fun textFor(chatId: String, messageId: String): String? =
        if (enabled) previews[MessageKey(chatId, messageId)] else null

    fun snapshot(): Map<Pair<String, String>, String> =
        if (enabled) previews.entries.associate { (key, text) -> (key.chatId to key.messageId) to text }
        else emptyMap()

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        liveText.clear()
        previews.clear()
        enabled = value
    }

    fun reset() {
        liveText.clear()
        previews.clear()
        removed.clear()
        acceptingNew = true
    }

    private fun markTerminal(key: MessageKey): Boolean {
        if (!acceptingNew || key in removed) return false
        if (removed.size >= maxTombstones) {
            // Forgetting tombstones would let late/stale live rows seed new previews for deleted IDs.
            acceptingNew = false
            liveText.clear()
            return false
        }
        return removed.add(key)
    }

    private fun <K> LinkedHashMap<K, String>.trimTo(limit: Int) {
        while (size > limit) entries.iterator().run {
            next()
            remove()
        }
    }
}
