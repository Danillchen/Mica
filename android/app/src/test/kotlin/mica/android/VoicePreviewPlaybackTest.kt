package mica.android

import org.junit.Assert.*
import org.junit.Test
import mica.android.VoicePreviewPlayback.Phase
import mica.android.VoicePreviewPlayback.State

class VoicePreviewPlaybackTest {
    private class FakePlayer : VoicePreviewPlayback.Player {
        lateinit var ready: () -> Unit
        lateinit var complete: () -> Unit
        lateinit var error: () -> Unit
        lateinit var seekComplete: () -> Unit
        var playCalls = 0
        var pauseCalls = 0
        var releaseCalls = 0
        val seekTargets = mutableListOf<Int>()
        val seekCalls get() = seekTargets.size
        var positionMs = 0
        var failStart = false

        override fun prepare(ready: () -> Unit, complete: () -> Unit, error: () -> Unit, seekComplete: () -> Unit) {
            this.ready = ready
            this.complete = complete
            this.error = error
            this.seekComplete = seekComplete
        }

        override fun play() { if (failStart) error("player failed"); playCalls++ }
        override fun pause() { pauseCalls++ }
        override fun seekTo(ms: Int) { seekTargets.add(ms) }
        override fun position() = positionMs
        override fun release() { releaseCalls++ }
    }

    private class FakeAudioFocus {
        var requests = 0
        var releases = 0
        var canPlay = true
        var loseWhileRequesting = false
        var afterRequest: () -> Unit = {}
        val losses = mutableListOf<() -> Unit>()

        fun request(onLost: () -> Unit): (() -> Unit)? {
            requests++
            if (!canPlay) return null
            losses.add(onLost)
            if (loseWhileRequesting) onLost()
            afterRequest()
            return { releases++ }
        }
    }

    private class Fixture {
        var state = State()
        val players = mutableListOf<FakePlayer>()
        val audio = FakeAudioFocus()
        var privateOutputs = emptySet<Int>()
        val playback = VoicePreviewPlayback(
            { FakePlayer().also { players.add(it) } },
            audio::request,
            { privateOutputs },
            { state = it }
        )

        fun prepare(): FakePlayer {
            playback.toggle()
            return players.last()
        }
    }

    @Test fun rapidTapsAndSeekDuringPreparationDoNotStartOrCancelPlayer() {
        val f = Fixture()
        val player = f.prepare()
        repeat(4) { f.playback.toggle() }
        f.playback.seekTo(500)
        f.playback.poll()
        assertEquals(listOf(player), f.players)
        assertEquals(State(Phase.Preparing), f.state)
        assertEquals(0, player.playCalls + player.releaseCalls + player.seekCalls)
        player.ready()
        player.ready()
        assertEquals(1, player.playCalls)
        assertEquals(State(Phase.Playing), f.state)
    }

    @Test fun pauseResumeAndSeekKeepPositionWithoutReopening() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        player.positionMs = 200
        f.playback.poll()
        assertEquals(State(Phase.Playing, 200), f.state)
        f.playback.toggle()
        assertEquals(State(Phase.Paused, 200), f.state)
        f.playback.seekTo(900)
        assertEquals(State(Phase.Paused, 200), f.state)
        player.positionMs = 896
        player.seekComplete()
        assertEquals(State(Phase.Paused, 896), f.state)
        f.playback.toggle()
        assertEquals(State(Phase.Playing, 896), f.state)
        assertEquals(1, player.pauseCalls)
        assertEquals(2, player.playCalls)
        assertEquals(1, f.players.size)
    }

    @Test fun sendingClosesPreviewBlocksInputAndIgnoresDelayedCallbacks() {
        val f = Fixture()
        val player = f.prepare()
        f.playback.setBlocked(true)
        player.ready()
        player.error()
        f.playback.seekTo(900)
        f.playback.toggle()
        assertEquals(State(), f.state)
        assertEquals(1, player.releaseCalls)
        assertEquals(0, player.playCalls + player.seekCalls)
        assertEquals(1, f.players.size)
        f.playback.setBlocked(false)
        assertNotSame(player, f.prepare())
    }

    @Test fun lateCallbacksFromOldClipDoNotAffectReplacement() {
        val f = Fixture()
        val previous = f.prepare()
        f.playback.close()
        val next = f.prepare()
        next.ready()
        previous.ready()
        previous.error()
        previous.complete()
        previous.seekComplete()
        assertEquals(State(Phase.Playing), f.state)
        assertEquals(1, previous.releaseCalls)
        assertEquals(0, next.releaseCalls)
    }

    @Test fun exceptionInPreparedCallbackIsContainedAndCanBeRetried() {
        val f = Fixture()
        val previous = f.prepare()
        previous.failStart = true
        previous.ready()
        assertEquals(State(Phase.Failed), f.state)
        assertEquals(1, previous.releaseCalls)
        assertEquals(1, f.audio.releases)
        val next = f.prepare()
        next.ready()
        assertEquals(State(Phase.Playing), f.state)
    }

    @Test fun completionAndRepeatedCloseReleaseExactlyOnce() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        player.complete()
        f.playback.close()
        assertEquals(State(), f.state)
        assertEquals(1, player.releaseCalls)
        assertEquals(1, f.audio.releases)
    }

    @Test fun mediaErrorClearsPositionAndAllowsRetry() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        f.playback.seekTo(250)
        player.error()
        assertEquals(State(Phase.Failed), f.state)
        assertEquals(1, player.releaseCalls)
        f.prepare()
        assertEquals(State(Phase.Preparing), f.state)
    }

    @Test fun rapidSeeksKeepDisplayedProgressUntilTheLatestTargetCompletes() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        player.positionMs = 100
        f.playback.poll()
        assertTrue(f.playback.seekTo(500))
        assertTrue(f.playback.seekTo(800))
        assertTrue(f.playback.seekTo(900))
        assertEquals(listOf(500), player.seekTargets)
        player.positionMs = 502
        f.playback.poll()
        player.seekComplete()
        assertEquals(State(Phase.Playing, 100), f.state)
        assertEquals(listOf(500, 900), player.seekTargets)
        f.playback.toggle()
        assertEquals(State(Phase.Paused, 100), f.state)
        player.positionMs = 897
        player.seekComplete()
        assertEquals(State(Phase.Paused, 897), f.state)
    }

    @Test fun returningToInFlightTargetDropsTheQueuedSeek() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        assertFalse(f.playback.seekTo(-1))
        f.playback.seekTo(500)
        f.playback.seekTo(800)
        f.playback.seekTo(500)
        player.positionMs = 501
        player.seekComplete()
        assertEquals(listOf(500), player.seekTargets)
        assertEquals(State(Phase.Playing, 501), f.state)
    }

    @Test fun closeDropsQueuedSeekAndIgnoresOldCompletion() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        f.playback.seekTo(500)
        f.playback.seekTo(800)
        f.playback.close()
        val next = f.prepare()
        next.ready()
        player.seekComplete()
        assertEquals(listOf(500), player.seekTargets)
        assertEquals(emptyList<Int>(), next.seekTargets)
        assertEquals(State(Phase.Playing), f.state)
    }

    @Test fun focusDenialDoesNotPlayAndAllowsRetryOnThePreparedPlayer() {
        val f = Fixture()
        f.audio.canPlay = false
        val player = f.prepare()
        assertEquals(0, f.audio.requests)
        player.ready()
        assertEquals(State(Phase.Paused, audioUnavailable = true), f.state)
        assertEquals(0, player.playCalls)
        assertEquals(0, f.audio.releases)

        f.audio.canPlay = true
        f.playback.toggle()
        assertEquals(State(Phase.Playing), f.state)
        assertEquals(1, player.playCalls)
        assertEquals(listOf(player), f.players)
    }

    @Test fun focusLossPausesAtCurrentPositionAndLateLossCannotPauseNewLease() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        player.positionMs = 540
        val previousLoss = f.audio.losses.single()
        previousLoss()
        assertEquals(State(Phase.Paused, 540), f.state)
        assertEquals(1, player.pauseCalls)
        assertEquals(1, f.audio.releases)
        assertEquals(1, player.playCalls)

        f.playback.toggle()
        assertEquals(State(Phase.Playing, 540), f.state)
        previousLoss()
        assertEquals(State(Phase.Playing, 540), f.state)
        assertEquals(1, player.pauseCalls)
        assertEquals(1, f.audio.releases)

        f.playback.setBlocked(true)
        assertEquals(State(), f.state)
        assertEquals(2, f.audio.releases)
    }

    @Test fun focusLostDuringAcquisitionReleasesGrantWithoutStartingAudio() {
        val f = Fixture()
        f.audio.loseWhileRequesting = true
        val player = f.prepare()
        player.ready()
        assertEquals(State(Phase.Paused, audioUnavailable = true), f.state)
        assertEquals(0, player.playCalls)
        assertEquals(1, f.audio.releases)
        f.playback.close()
        assertEquals(1, f.audio.releases)
    }

    @Test fun outputRouteLossPausesAtTheActualPositionUntilAnExplicitResume() {
        val f = Fixture()
        f.playback.onOutputBecomingNoisy() // An idle controller does not poison a later tap.
        val player = f.prepare()
        player.ready()
        player.positionMs = 732

        f.playback.onOutputBecomingNoisy()
        f.playback.onOutputBecomingNoisy()
        f.playback.poll()
        assertEquals(State(Phase.Paused, 732), f.state)
        assertEquals(1, player.pauseCalls)
        assertEquals(1, player.playCalls)
        assertEquals(1, f.audio.releases)

        f.playback.toggle()
        assertEquals(State(Phase.Playing, 732), f.state)
        assertEquals(2, player.playCalls)
        assertEquals(listOf(player), f.players)
    }

    @Test fun outputRouteLossWhilePreparingPreventsAutoplayWhenReady() {
        val f = Fixture()
        val player = f.prepare()
        f.playback.onOutputBecomingNoisy()
        assertEquals(State(Phase.Preparing), f.state)

        player.ready()
        player.ready()
        assertEquals(State(Phase.Paused), f.state)
        assertEquals(0, player.playCalls)
        assertEquals(0, f.audio.requests)

        f.playback.toggle()
        assertEquals(State(Phase.Playing), f.state)
        assertEquals(1, player.playCalls)
        assertEquals(1, f.audio.requests)
    }

    @Test fun outputRouteLossKeepsTheInFlightAndQueuedSeekWhilePaused() {
        val f = Fixture()
        val player = f.prepare()
        player.ready()
        player.positionMs = 100
        f.playback.poll()
        f.playback.seekTo(500)
        f.playback.seekTo(900)

        f.playback.onOutputBecomingNoisy()
        assertEquals(State(Phase.Paused, 100), f.state)
        player.positionMs = 501
        player.seekComplete()
        player.positionMs = 897
        player.seekComplete()
        assertEquals(listOf(500, 900), player.seekTargets)
        assertEquals(State(Phase.Paused, 897), f.state)
        assertEquals(1, player.playCalls)
    }

    @Test fun privateRouteMissingAtReadySuppressesAutoplayWithoutAnyBroadcast() {
        val f = Fixture()
        f.privateOutputs = setOf(7)
        val player = f.prepare()
        f.privateOutputs = emptySet()

        player.ready()
        assertEquals(State(Phase.Paused), f.state)
        assertEquals(0, player.playCalls)
        assertEquals(0, f.audio.requests)

        f.playback.toggle()
        assertEquals(State(Phase.Playing), f.state)
        assertEquals(1, player.playCalls)
        assertEquals(listOf(player), f.players)
    }

    @Test fun unplugAndReplugDuringPreparationDoesNotRestoreAutoplay() {
        val f = Fixture()
        f.privateOutputs = setOf(7)
        val player = f.prepare()
        f.playback.onPrivateOutputsRemoved(setOf(7))
        // The same headphones were reconnected before the platform player called ready.
        player.ready()

        assertEquals(State(Phase.Paused), f.state)
        assertEquals(0, player.playCalls)
        assertEquals(0, f.audio.requests)
        f.playback.toggle()
        assertEquals(1, player.playCalls)
    }

    @Test fun privateRouteIsRecheckedAfterGettingFocusAndBeforeAutomaticPlay() {
        val f = Fixture()
        f.privateOutputs = setOf(7)
        val player = f.prepare()
        f.audio.afterRequest = { f.privateOutputs = emptySet() }

        player.ready()
        assertEquals(State(Phase.Paused), f.state)
        assertEquals(1, f.audio.requests)
        assertEquals(1, f.audio.releases)
        assertEquals(0, player.playCalls)

        f.playback.toggle()
        assertEquals(State(Phase.Playing), f.state)
        assertEquals(1, player.playCalls)
    }

    @Test fun unrelatedDeviceRemovalDoesNotSuppressAnUnchangedPrivateRoute() {
        val f = Fixture()
        f.privateOutputs = setOf(7)
        val player = f.prepare()
        f.playback.onPrivateOutputsRemoved(setOf(8))
        player.ready()

        assertEquals(State(Phase.Playing), f.state)
        assertEquals(1, player.playCalls)
    }
}
