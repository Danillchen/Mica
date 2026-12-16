package mica.android

internal data class HistoryPage(
    val messages: List<ConversationMessage>,
    val hasMore: Boolean
)

internal object HistoryPagination {

    fun merge(
        current: List<ConversationMessage>,
        older: List<ConversationMessage>,
        oldest: Long
    ): HistoryPage {

        val existingIds = current
            .map { it.id }
            .toHashSet()

        val additions = older.filter {
            it.id !in existingIds
        }

        val merged = (additions + current)
            .distinctBy { it.id }
            .sortedWith(
                compareBy<ConversationMessage> {
                    it.time ?: Long.MIN_VALUE
                }.thenBy { it.id.toBigInteger() }
            )

        val earlier = additions.any {
            it.time != null && it.time < oldest
        }

        return HistoryPage(
            messages = merged,
            hasMore = earlier
        )
    }
}