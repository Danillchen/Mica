package mica.android

import kotlin.math.abs

/** Local directional lock for one pointer. Distances are in the same units as the thresholds. */
internal class MediaSwipeDismissPolicy(private val slop: Float, private val distance: Float) {
    internal enum class Phase { Tracking, Downward, Rejected }

    init { require(slop.isFinite() && distance.isFinite() && slop >= 0f && distance > slop) }

    var phase = Phase.Tracking
        private set
    private var x = 0f
    private var y = 0f

    val dragDistance: Float get() = if (phase == Phase.Downward) (y - slop).coerceAtLeast(0f) else 0f

    fun move(dx: Float, dy: Float): Phase {
        if (phase == Phase.Rejected) return phase
        x += dx
        y += dy
        if (!x.isFinite() || !y.isFinite()) {
            cancel()
        } else if (phase == Phase.Tracking) {
            val horizontal = abs(x)
            phase = when {
                y > slop && dominantDownward() -> Phase.Downward
                horizontal > slop && horizontal >= abs(y) -> Phase.Rejected
                y < -slop && -y >= horizontal -> Phase.Rejected
                else -> Phase.Tracking
            }
        }
        return phase
    }

    /** Release is the only point that can dismiss, and only after an earlier direction lock. */
    fun release(dx: Float = 0f, dy: Float = 0f): Boolean {
        val wasDownward = phase == Phase.Downward
        if (wasDownward) move(dx, dy)
        val accepted = wasDownward && phase == Phase.Downward && y >= distance && dominantDownward()
        cancel()
        return accepted
    }

    fun cancel() { phase = Phase.Rejected }

    private fun dominantDownward(): Boolean = y > 0f && y >= abs(x) * 1.25f
}

/** Pulling down half a viewport reveals most of the conversation, without hiding the image before release. */
internal fun mediaDragFraction(offset: Float, height: Float): Float =
    if (height > 0f && height.isFinite() && offset.isFinite()) (offset * 2f / height).coerceIn(0f, 1f) else 0f
