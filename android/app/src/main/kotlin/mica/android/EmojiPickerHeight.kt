package mica.android

/** A compact keyboard-like panel, limited by the actual remaining viewport when it is smaller. */
internal fun emojiPickerHeightDp(windowHeightDp: Int, availableHeightDp: Int = windowHeightDp): Int {
    val viewport = minOf(windowHeightDp, availableHeightDp).coerceAtLeast(0)
    val preferred = (viewport * 34L / 100L).toInt().coerceIn(124, 244)
    // Leave room for chat whenever there's enough height for the header and a tappable row.
    val timelineCap = maxOf(viewport / 2, 112)
    return minOf(preferred, timelineCap, viewport)
}
