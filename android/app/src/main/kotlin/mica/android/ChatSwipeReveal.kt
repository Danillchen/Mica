package mica.android

/** Shift toward Start to reveal the action at End, regardless of the layout direction. */
internal data class ChatSwipeReveal(val width: Float, val rightToLeft: Boolean) {
    private val direction = if (rightToLeft) 1f else -1f

    fun drag(reveal: Float, deltaX: Float): Float =
        (reveal + deltaX * direction).coerceIn(0f, width)

    fun shift(reveal: Float): Float = reveal * direction

    fun shouldActivate(reveal: Float): Boolean = width > 0f && reveal >= width * .78f
}
