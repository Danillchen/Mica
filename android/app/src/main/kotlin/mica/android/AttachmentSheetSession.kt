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

internal fun <T> keepEligiblePhotos(
    chosen: List<T>,
    attached: Set<T>,
    available: Int
): List<T> = chosen.asSequence().filterNot { it in attached }.distinct().take(available.coerceAtLeast(0)).toList()
