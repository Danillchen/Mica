package mica.android

/** The only persistable lookup state: the text in an open, local search pane. */
@ConsistentCopyVisibility
internal data class LocalMessageSearch private constructor(val query: String?) {
    fun withQuery(text: String): LocalMessageSearch =
        if (query == null) this else LocalMessageSearch(text.take(QUERY_LIMIT))

    fun saveForChat(chatId: String): List<String> =
        query?.let { listOf(PANE, chatId, it) }.orEmpty()

    companion object {
        private const val PANE = "local-message-search"
        private const val QUERY_LIMIT = 256
        val Closed = LocalMessageSearch(null)

        fun open(): LocalMessageSearch = LocalMessageSearch("")

        fun restoreForChat(chatId: String, saved: List<String>): LocalMessageSearch? =
            if (saved.size == 3 && saved[0] == PANE && saved[1] == chatId) open().withQuery(saved[2]) else null
    }
}

/** In the normal pane a full-history search always starts with a fresh, explicit tap. */
internal fun shouldStartMessageLookup(normal: Boolean, attempt: Int): Boolean = !normal || attempt > 0
