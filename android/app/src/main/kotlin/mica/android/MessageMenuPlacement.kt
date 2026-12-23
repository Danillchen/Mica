package mica.android

/** Pixel coordinates relative to the safe drawing area of the popup. */
internal data class MessageMenuPlacement(
    val x: Int,
    val edge: Int,
    val above: Boolean,
    val availableHeight: Int,
    val width: Int
) {
    fun top(height: Int): Int = if (above) edge - height.coerceIn(0, availableHeight) else edge
}

internal fun placeMessageMenu(
    width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int,
    outgoing: Boolean, preferredWidth: Int, minimumHeight: Int, gap: Int
): MessageMenuPlacement {
    val w = preferredWidth.coerceIn(0, width)
    val x = (if (outgoing) right - w else left).coerceIn(0, width - w)
    val above = (top - gap).coerceIn(0, height)
    val below = (height - bottom - gap).coerceIn(0, height)
    val minHeight = minimumHeight.coerceIn(0, height)
    // In landscape, keep the message visible by using the empty side of the screen.
    if (maxOf(above, below) < minHeight) {
        val leftSpace = left - gap
        val rightSpace = width - right - gap
        if (maxOf(leftSpace, rightSpace) >= w) {
            val sideX = if (rightSpace > leftSpace) right + gap else left - gap - w
            return MessageMenuPlacement(sideX.coerceIn(0, width - w), 0, false, height, w)
        }
    }
    // A very tall photo or text can occupy the entire viewport. Overlap only as much as necessary.
    val useAbove = above > below
    val space = maxOf(above, below, minHeight)
    return MessageMenuPlacement(x, if (useAbove) space else height - space, useAbove, space, w)
}
