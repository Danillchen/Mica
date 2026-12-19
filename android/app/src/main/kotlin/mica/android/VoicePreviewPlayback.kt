package mica.android

/** Main-thread controller for the local audio draft preview. */
internal class VoicePreviewPlayback(
    private val open: () -> Player,
    private val requestAudioFocus: (onLost: () -> Unit) -> (() -> Unit)?,
    private val privateOutputIds: () -> Set<Int>,
    private val onState: (State) -> Unit
) {
    interface Player {
        fun prepare(ready: () -> Unit, complete: () -> Unit, error: () -> Unit, seekComplete: () -> Unit)
        fun play()
        fun pause()
        fun seekTo(ms: Int)
        fun position(): Int
        fun release()
    }

    enum class Phase { Idle, Preparing, Playing, Paused, Failed }
    data class State(
        val phase: Phase = Phase.Idle,
        val position: Int = 0,
        val audioUnavailable: Boolean = false
    )

    private var player: Player? = null
    private var state = State()
    private var blocked = false
    private var pendingAutoplay: PendingMediaAutoplay? = null
    private var activeSeek: Int? = null
    private var queuedSeek: Int? = null
    private class FocusLease(var abandon: (() -> Unit)? = null)
    private var focusLease: FocusLease? = null

    fun setBlocked(value: Boolean) {
        if (blocked == value) return
        blocked = value
        if (value) close()
    }

    fun toggle() {
        if (blocked) return
        when (state.phase) {
            Phase.Idle, Phase.Failed -> start()
            Phase.Preparing -> Unit
            Phase.Playing -> withPlayer(::pause)
            Phase.Paused -> withPlayer { playWithFocus(it) }
        }
    }

    fun seekTo(ms: Int): Boolean {
        if (blocked || !canSeek() || ms < 0) return false
        if (activeSeek != null) {
            queuedSeek = ms.takeUnless { it == activeSeek }
            return true
        }
        withPlayer { requestSeek(it, ms) }
        return canSeek()
    }

    fun onOutputBecomingNoisy() {
        if (blocked) return
        when (state.phase) {
            Phase.Playing -> withPlayer(::pause)
            Phase.Preparing -> {
                pendingAutoplay?.suppress()
                clearFocus()
            }
            else -> Unit
        }
    }

    fun onPrivateOutputsRemoved(removed: Set<Int>) {
        if (!blocked && state.phase == Phase.Preparing) pendingAutoplay?.onOutputsRemoved(removed)
    }

    fun poll() {
        if (!blocked && state.phase == Phase.Playing && activeSeek == null) {
            withPlayer { publish(Phase.Playing, it.position()) }
        }
    }

    fun close() = reset(Phase.Idle)

    private fun canSeek() = state.phase == Phase.Playing || state.phase == Phase.Paused

    private fun start() {
        try {
            val autoplay = PendingMediaAutoplay(currentPrivateOutputs())
            pendingAutoplay = autoplay
            val current = open()
            player = current
            publish(Phase.Preparing)
            current.prepare(
                ready = {
                    if (player === current && !blocked && state.phase == Phase.Preparing && pendingAutoplay === autoplay) {
                        try {
                            withPlayer {
                                if (autoplay.canStart(currentPrivateOutputs())) {
                                    // Acquiring audio focus may take time; recheck just before automatic play.
                                    playWithFocus(it) { autoplay.canStart(currentPrivateOutputs()) }
                                } else publish(Phase.Paused, it.position())
                            }
                        } finally {
                            if (pendingAutoplay === autoplay) pendingAutoplay = null
                        }
                    }
                },
                complete = { if (player === current) close() },
                error = { if (player === current) reset(Phase.Failed) },
                seekComplete = {
                    if (player === current && !blocked && canSeek() && activeSeek != null) {
                        val next = queuedSeek
                        activeSeek = null
                        queuedSeek = null
                        withPlayer {
                            if (next == null) publish(state.phase, it.position(), state.audioUnavailable)
                            else requestSeek(it, next)
                        }
                    }
                }
            )
        } catch (_: Exception) {
            reset(Phase.Failed)
        }
    }

    private fun currentPrivateOutputs(): Set<Int> = runCatching { privateOutputIds() }.getOrDefault(emptySet())

    private fun playWithFocus(current: Player, mayStart: (() -> Boolean)? = null) {
        val lease = FocusLease()
        focusLease = lease
        val abandon = requestAudioFocus {
            // An Android focus event already queued for a prior play must not pause a new play.
            if (focusLease === lease && player === current) {
                if (state.phase == Phase.Playing) withPlayer(::pause) else clearFocus()
            }
        }
        if (abandon == null || focusLease !== lease) {
            if (focusLease === lease) clearFocus()
            runCatching { abandon?.invoke() }
            if (player === current) publish(Phase.Paused, state.position, audioUnavailable = true)
            return
        }

        lease.abandon = abandon
        if (mayStart?.invoke() == false) {
            clearFocus()
            publish(Phase.Paused, current.position())
            return
        }
        current.play()
        if (player === current) {
            if (focusLease === lease) publish(Phase.Playing, state.position) else pause(current)
        }
    }

    private fun pause(current: Player) {
        current.pause()
        clearFocus()
        publish(Phase.Paused, if (activeSeek == null) current.position() else state.position)
    }

    private fun clearFocus() {
        val lease = focusLease
        focusLease = null
        runCatching { lease?.abandon?.invoke() }
    }

    private fun requestSeek(player: Player, ms: Int) {
        activeSeek = ms
        player.seekTo(ms)
    }

    private inline fun withPlayer(block: (Player) -> Unit) {
        val current = player ?: return
        try {
            block(current)
        } catch (_: Exception) {
            if (player === current) reset(Phase.Failed)
        }
    }

    private fun reset(phase: Phase) {
        val previous = player
        player = null
        pendingAutoplay = null
        activeSeek = null
        queuedSeek = null
        clearFocus()
        if (previous != null) runCatching { previous.release() }
        publish(phase)
    }

    private fun publish(phase: Phase, position: Int = 0, audioUnavailable: Boolean = false) {
        val next = State(phase, position, audioUnavailable)
        if (next != state) {
            state = next
            onState(next)
        }
    }
}
