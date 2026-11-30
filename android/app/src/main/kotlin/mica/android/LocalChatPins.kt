package mica.android

import android.content.Context

internal object LocalChatPins {

    private const val STORAGE = "mica-local-chat-pins"
    private const val KEY = "ordered-pins"

    private fun preferences(context: Context) =
        context.getSharedPreferences(
            STORAGE, Context.MODE_PRIVATE
        )

    fun read(context: Context): List<String> =
        preferences(context)
            .getString(KEY, "")
            .orEmpty()
            .split(',')
            .filter { it.isNotBlank() }
            .distinct()

    fun toggle(context: Context, id: String): List<String> {
        val current = read(context)

        val updated = if (id in current) {
            current.filterNot { it == id }
        } else {
            listOf(id) + current
        }

        preferences(context).edit()
            .putString(KEY, updated.joinToString(","))
            .apply()

        return updated
    }

    fun save(context: Context, ids: List<String>) {
        preferences(context).edit()
            .putString(KEY, ids.distinct().joinToString(","))
            .apply()
    }

    fun clear(context: Context) {
        preferences(context).edit().clear().apply()
    }
}

internal fun orderLocalChats(
    chats: List<Chat>,
    pinnedIds: List<String>
): List<Chat> {
    val ranks = pinnedIds.withIndex()
        .associate { it.value to it.index }

    return chats
        .map { it.copy(pinned = it.id in ranks) }
        .sortedBy { ranks[it.id] ?: Int.MAX_VALUE }
}