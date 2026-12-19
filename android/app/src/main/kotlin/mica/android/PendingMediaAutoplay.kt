package mica.android

/** A play request can wait for preparation and a video surface, but not silently change its output. */
internal class PendingMediaAutoplay(initialPrivateOutputs: Set<Int>) {
    private val initial = initialPrivateOutputs.toSet()
    private var suppressed = false

    fun suppress() { suppressed = true }

    fun onOutputsRemoved(removed: Set<Int>) {
        if (initial.any { it in removed }) suppress()
    }

    fun canStart(currentPrivateOutputs: Set<Int>): Boolean {
        if (!currentPrivateOutputs.containsAll(initial)) suppress()
        return !suppressed
    }
}
