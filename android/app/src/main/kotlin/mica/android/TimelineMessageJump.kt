package mica.android

/** Identity matters: a second tap on the same target is a new request. */
internal class TimelineMessageJump(val chatId: String, val messageId: String) {
    fun isCurrent(pending: TimelineMessageJump?, activeChatId: String): Boolean =
        this === pending && chatId == activeChatId

    fun marksRow(activeChatId: String, rowId: String, removed: Boolean): Boolean =
        !removed && activeChatId == chatId && rowId == messageId

    fun isVisible(
        expectedIndex: Int, rowKey: Any?, rowIndex: Int, rowStart: Int, rowSize: Int,
        viewportStart: Int, viewportEnd: Int
    ): Boolean {
        if (rowKey != messageId || expectedIndex < 0 || rowIndex != expectedIndex) return false
        val required = minOf(rowSize.toLong(), viewportEnd.toLong() - viewportStart)
        val shown = minOf(rowStart.toLong() + rowSize, viewportEnd.toLong()) - maxOf(rowStart, viewportStart)
        return required > 0 && shown * 2 >= required
    }
}
