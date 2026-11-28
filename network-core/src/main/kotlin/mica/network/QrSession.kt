package mica.network

import mica.protocol.Value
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
            val issued = request(run, LocalContract.QR_BEGIN, Value.Nil, run.deadline)
            val id = issued.text("attempt")
            val qr = issued.text("display")
            val ttl = issued.millis("ttlMs")
            val interval = issued.millis("pollMs")
            val deadline = minOf(run.deadline, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttl))
            run.deadline = deadline
            checkActive(run)
            display(QrPresentation(qr))
            val identity = LocalContract.fields("attempt" to Value.Text(id))
            poll(run, interval, deadline, identity)
        } catch (_: TimeoutException) {
            finish(run, AuthState.EXPIRED)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            finish(run, AuthState.CANCELLED)
        } catch (_: Exception) {
            finish(run, if (System.nanoTime() >= run.deadline) AuthState.EXPIRED else AuthState.FAILED)
        }
    }

    private fun poll(run: Attempt, interval: Long, deadline: Long, identity: Value): AuthState {
        while (true) {
            waitPoll(run, interval, deadline)
            val response = request(run, LocalContract.QR_POLL, identity, deadline)
            when (response.text("status")) {
                "waiting" -> Unit
                "confirmed" -> {
                    val complete = request(run, LocalContract.QR_COMPLETE, identity, deadline)
                    return when (complete.text("status")) {
                        "authorized" -> finish(run, AuthState.AUTHORIZED, complete.text("token"))
                        "passwordRequired" -> finish(run, AuthState.PASSWORD_REQUIRED)
                        "expired" -> finish(run, AuthState.EXPIRED)
                        "denied" -> finish(run, AuthState.DENIED)
                        else -> finish(run, AuthState.FAILED)
                    }
                }
                "expired" -> return finish(run, AuthState.EXPIRED)
                "denied" -> return finish(run, AuthState.DENIED)
                "passwordRequired" -> return finish(run, AuthState.PASSWORD_REQUIRED)
                else -> return finish(run, AuthState.FAILED)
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

    private fun request(run: Attempt, op: Int, body: Value, deadline: Long): Value.Object {
        val time = remainingMillis(deadline)
        val future = lock.withLock {
            checkActive(run)
            network.request(op, body, minOf(1500, time)).also { run.pending = it }
        }
        val response = future.get(time, TimeUnit.MILLISECONDS)
        remainingMillis(deadline)
        checkActive(run)
        return response.body as? Value.Object ?: error("Invalid synthetic authorization response")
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
                network.request(LocalContract.END).get(2, TimeUnit.SECONDS)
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

    private fun Value.Object.text(name: String): String =
        (fields[name] as? Value.Text)?.value?.takeIf { it.isNotEmpty() }
            ?: error("Invalid synthetic authorization field")

    private fun Value.Object.millis(name: String): Long =
        (fields[name] as? Value.Integer)?.value?.longValueExact()?.takeIf { it in 1..60_000 }
            ?: error("Invalid synthetic authorization interval")
}
