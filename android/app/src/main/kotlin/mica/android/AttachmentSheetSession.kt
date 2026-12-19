package mica.android

/** A close or a picker handoff consumes this opening, even while its exit animation is running. */
internal class AttachmentSheetSession {
    private var consumed = false

    fun finish(visible: Boolean, action: () -> Unit): Boolean {
        if (!visible || consumed) return false
        consumed = true
        action()
        return true
    }
}

/** An opening lives in memory and belongs only to its original conversation. */
internal class AttachmentSheetOpening<T>(val chatId: String, private val state: T) {
    fun forChat(currentChatId: String?): T? = state.takeIf { currentChatId == chatId }
}

internal fun <T> keepEligiblePhotos(
    chosen: List<T>,
    attached: Set<T>,
    available: Int
): List<T> = chosen.asSequence().filterNot { it in attached }.distinct().take(available.coerceAtLeast(0)).toList()
