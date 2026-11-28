package mica.network

import mica.protocol.Packet
import java.util.concurrent.*
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class AuthState { IDLE, WAITING, AUTHORIZED, EXPIRED, DENIED, CANCELLED, PASSWORD_REQUIRED, FAILED, CLOSED }

/** Display-only data. Its default representation is deliberately redacted. */
class QrPresentation internal constructor(val displayPayload: String) {
    override fun toString() = "QrPresentation"
}

class QrSession(private val network: Network, private val overallTimeoutMs: Long = 5000) : AutoCloseable {
    private class Attempt(var deadline: Long) {
        var pending: CompletableFuture<*>? = null
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var attempt: Attempt? = null
    private var token: String? = null
    private val contract = network.authorization
    @Volatile var state = AuthState.IDLE
        private set

    init {
        require(overallTimeoutMs in 1..60_000)
        network.onTermination {
            lock.withLock {
                token = null
                if (state in setOf(AuthState.WAITING, AuthState.AUTHORIZED)) state = AuthState.FAILED
                abandon()
            }
        }
    }

    fun hasSession(): Boolean = lock.withLock { token != null }

    /** Runs on a caller-owned thread; cancel() can be called from a second thread. */
    fun login(display: (QrPresentation) -> Unit): AuthState {
        val run = lock.withLock {
            check(state == AuthState.IDLE && network.state == ConnectionState.OPEN)
            state = AuthState.WAITING
            Attempt(System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(overallTimeoutMs)).also { attempt = it }
        }
        return try {
            val ticket = contract.ticket(request(run, contract.begin(), run.deadline))
            val deadline = minOf(run.deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ticket.ttlMs))
            run.deadline = deadline
            checkActive(run)
            display(QrPresentation(ticket.display))
            poll(run, deadline, ticket)
        } catch (_: AuthorizationDenied) {
            finish(run, AuthState.DENIED)
        } catch (_: AdditionalFactor) {
            finish(run, AuthState.PASSWORD_REQUIRED)
        } catch (_: TimeoutException) {
            finish(run, AuthState.EXPIRED)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            finish(run, AuthState.CANCELLED)
        } catch (_: Exception) {
            finish(run, if (System.nanoTime() >= run.deadline) AuthState.EXPIRED else AuthState.FAILED)
        }
    }

    private fun poll(run: Attempt, deadline: Long, ticket: QrTicket): AuthState {
        while (true) {
            waitPoll(run, ticket.pollMs.coerceAtMost(60_001), deadline)
            when (val status = contract.result(request(run, contract.poll(ticket), deadline), completion = false)) {
                QrResult.Waiting -> Unit
                QrResult.Confirmed -> {
                    val complete = contract.result(request(run, contract.complete(ticket), deadline), completion = true)
                    return when (complete) {
                        is QrResult.Authorized -> finish(run, AuthState.AUTHORIZED, complete.token)
                        is QrResult.Terminal -> finish(run, complete.state)
                        else -> finish(run, AuthState.FAILED)
                    }
                }
                is QrResult.Authorized -> return finish(run, AuthState.AUTHORIZED, status.token)
                is QrResult.Terminal -> return finish(run, status.state)
            }
        }
    }

    private fun waitPoll(run: Attempt, interval: Long, deadline: Long) {
        val next = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(interval)
        lock.withLock {
            while (true) {
                checkActive(run)
                val remaining = minOf(deadline, next) - System.nanoTime()
                if (remaining <= 0) {
                    remainingMillis(deadline)
                    return
                }
                changed.awaitNanos(remaining)
            }
        }
    }

    private fun request(run: Attempt, request: AuthRequest, deadline: Long): Packet {
        val time = remainingMillis(deadline)
        val future = lock.withLock {
            checkActive(run)
            network.request(request.opcode, request.body, minOf(10_000, time)).also { run.pending = it }
        }
        val response = future.get(time, TimeUnit.MILLISECONDS)
        remainingMillis(deadline)
        checkActive(run)
        return response
    }

    private fun remainingMillis(deadline: Long): Long {
        val time = deadline - System.nanoTime()
        if (time <= 0) throw TimeoutException()
        return TimeUnit.NANOSECONDS.toMillis(time).coerceAtLeast(1)
    }

    private fun checkActive(run: Attempt) = lock.withLock {
        if (attempt !== run) throw CancellationException()
    }

    private fun finish(run: Attempt, result: AuthState, value: String? = null): AuthState =
        lock.withLock {
            if (attempt === run) {
                token = value
                state = result
                abandon()
            }
            state
        }

    fun cancel() {
        lock.withLock {
            if (attempt == null) return
            state = AuthState.CANCELLED
            abandon()
        }
    }

    private fun abandon() {
        val previous = attempt
        attempt = null
        previous?.pending?.cancel(false)
        changed.signalAll()
    }

    fun logout() {
        val authenticated = lock.withLock {
            val active = token != null
            token = null
            state = AuthState.CLOSED
            abandon()
            active
        }
        try {
            if (authenticated && network.state == ConnectionState.OPEN) {
                contract.logout()?.let { network.request(it.opcode, it.body).get(2, TimeUnit.SECONDS) }
            }
        } finally { network.close() }
    }

    override fun close() {
        lock.withLock {
            token = null
            state = AuthState.CLOSED
            abandon()
        }
        network.close()
    }

}
