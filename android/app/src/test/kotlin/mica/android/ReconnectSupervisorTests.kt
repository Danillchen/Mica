package mica.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ReconnectSupervisorTests {
    @Test fun backsOffAndCapsWithJitter() {
        assertEquals(listOf(1120L, 2120L, 4120L, 8120L, 16120L, 30120L, 30120L),
            (0..6).map { reconnectDelay(it, 120) })
        assertEquals(30_250L, reconnectDelay(99, 900))
    }

    @Test fun recoversAfterTemporaryFailureWithoutParallelAttempts() = runBlocking {
        val pauses = mutableListOf<Long>()
        val supervisor = ReconnectSupervisor(wait = { pauses.add(it); Unit }, jitter = { 0 })
        var attempts = 0
        supervisor.run(flowOf(RouteState(true)), withoutNetwork = { fail("Unexpected offline") }, attempt = { retry ->
            assertEquals(attempts > 0, retry)
            attempts++
            if (attempts == 1) {
                supervisor.run(flowOf(RouteState(true)), {}, { fail("Parallel attempt"); ConnectionAttempt.Stop })
            }
            when (attempts) {
                1, 2 -> ConnectionAttempt.Retry
                3 -> ConnectionAttempt.RetryAfterReady
                else -> ConnectionAttempt.Stop
            }
        })
        assertEquals(4, attempts)
        assertEquals(listOf(1000L, 2000L, 1000L), pauses)
    }

    @Test fun routeLossCancelsCurrentAttemptAndWaitsForRecovery() = runBlocking {
        val routes = MutableStateFlow(RouteState(true))
        val started = CompletableDeferred<Unit>()
        val offline = CompletableDeferred<Unit>()
        val restored = CompletableDeferred<Unit>()
        val blocked = CompletableDeferred<Unit>()
        var active = 0
        val job = launch {
            ReconnectSupervisor().run(routes, { offline.complete(Unit) }, { retry ->
                assertEquals(0, active)
                active++
                try {
                    if (retry) restored.complete(Unit) else started.complete(Unit)
                    blocked.await()
                    ConnectionAttempt.Stop
                } finally { active-- }
            })
        }
        withTimeout(2000) { started.await() }
        routes.value = RouteState(false)
        withTimeout(2000) { offline.await() }
        assertEquals(0, active)
        routes.value = RouteState(true)
        withTimeout(2000) { restored.await() }
        job.cancelAndJoin()
        assertEquals(0, active)
    }

    @Test fun cancelsBackoffWithoutStartingAnotherAttempt() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val hold = CompletableDeferred<Unit>()
        var count = 0
        val job = launch {
            ReconnectSupervisor(wait = { waiting.complete(Unit); hold.await() })
                .run(flowOf(RouteState(true)), {}, { count++; ConnectionAttempt.Retry })
        }
        withTimeout(2000) { waiting.await() }
        job.cancelAndJoin()
        assertEquals(1, count)
    }

    @Test fun invalidSessionIsExplicit() {
        assertTrue(invalidSavedSession("token.expired"))
        assertFalse(invalidSavedSession("client.unsupported-version"))
        assertFalse(invalidSavedSession(null))
    }

    @Test fun resumesHistoryAndModesAndKeepsUnconfirmedUntilExactClientId() {
        val chat = Chat("1", "Fixture", "")
        val original = ConversationMessage("10", "1", 100, "text", true, false, false)
        val incoming = original.copy(id = "11", time = 110, clientId = -4)
        val edited = original.copy(text = "edited", edited = true, revision = 200)
        val state = ConversationState(chat, draft = "text", messages = listOf(original),
            reply = original, sendUnconfirmed = true)
        val messages = ConversationMerge.merge(state.messages, listOf(edited, incoming, incoming))
        val uncertain = refreshedConversation(state, chat, messages, -5)
        assertEquals("text", uncertain.draft)
        assertEquals("edited", uncertain.reply?.text)
        assertTrue(uncertain.sendUnconfirmed)
        assertEquals(2, messages.size)
        assertFalse(refreshedConversation(state, chat, messages, -4).sendUnconfirmed)
        assertNull(refreshedConversation(state, chat, listOf(original.copy(removed = true)), null).reply)
        assertEquals(100L, historyBefore(messages, 110))
    }
}
