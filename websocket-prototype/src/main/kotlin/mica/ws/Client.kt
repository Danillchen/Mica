package mica.ws

import com.google.gson.JsonObject
import java.net.ProxySelector
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

enum class State { DISCONNECTED, CONNECTING, ACTIVE, RECONNECTING, FAILED, STOPPING, STOPPED }
enum class Direction { OUT, IN, LOCAL }
data class Entry(val at: Instant, val direction: Direction, val op: Op?, val bytes: Int?, val failure: Failure?)

class Client(
    trust: SSLContext,
    port: Int,
    private val timeoutMs: Long = 1_500,
    private val retryMs: Long = 150,
    private val log: (Entry) -> Unit = {}
) : AutoCloseable {
    private val uri = URI("wss://127.0.0.1:${port.also { require(it in 1..65535) }}/mica-test")
    private val lock = Any()
    private val stopped = AtomicBoolean()
    private val ids = AtomicInteger()
    private val io = Executors.newFixedThreadPool(2) { Thread(it, "mica-wss-http") }
    private val writer = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16), { Thread(it, "mica-wss-write") }
    )
    private val timer = ScheduledThreadPoolExecutor(1) { Thread(it, "mica-wss-timer") }.apply {
        removeOnCancelPolicy = true
    }
    private val http = HttpClient.newBuilder().executor(io).sslContext(trust)
        .proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofMillis(timeoutMs)).build()
    private val supervisor = Thread(::supervise, "mica-wss-session")
    private val ready = CompletableFuture<Unit>()
    private val events = ArrayBlockingQueue<Envelope>(64)
    private var current: Channel? = null
    private var opening: CompletableFuture<WebSocket>? = null
    @Volatile private var authorized = false
    @Volatile var state = State.DISCONNECTED
        private set
    @Volatile var lastFailure: Failure? = null
        private set

    fun start(): CompletableFuture<Unit> = synchronized(lock) {
        check(state == State.DISCONNECTED && !stopped.get())
        state = State.CONNECTING
        supervisor.start()
        ready.copy()
    }

    fun request(op: Op, payload: JsonObject = JsonObject()): CompletableFuture<Envelope> =
        synchronized(lock) { current.takeIf { state == State.ACTIVE } }
            ?.request(op, payload) ?: failed(Failure.TRANSPORT)

    fun ping(): CompletableFuture<Unit> =
        synchronized(lock) { current.takeIf { state == State.ACTIVE } }
            ?.ping() ?: failed(Failure.TRANSPORT)

    fun event(waitMs: Long): Envelope? = events.poll(waitMs, TimeUnit.MILLISECONDS)
    internal fun markAuthorized() { authorized = true }

    private fun supervise() {
        try {
            for (attempt in 0..2) {
                if (stopped.get()) return
                if (attempt > 0) {
                    state = State.RECONNECTING
                    Thread.sleep(retryMs * attempt)
                }
                val channel = Channel()
                val failure = try {
                    val connecting = synchronized(lock) {
                        if (stopped.get()) return
                        current = channel
                        http.newWebSocketBuilder().connectTimeout(Duration.ofMillis(timeoutMs))
                            .buildAsync(uri, channel).also { opening = it }
                    }
                    connecting.whenComplete { ws, _ -> if (stopped.get()) ws?.abort() }
                    connecting.get(timeoutMs, TimeUnit.MILLISECONDS)
                    channel.request(Op.OPEN, fields("client" to "mica-local")).get(timeoutMs * 2, TimeUnit.MILLISECONDS)
                    if (authorized) {
                        channel.request(Op.RESUME, fields()).get(timeoutMs * 2, TimeUnit.MILLISECONDS)
                    }
                    synchronized(lock) {
                        if (stopped.get()) return
                        state = State.ACTIVE
                    }
                    ready.complete(Unit)
                    channel.finished.get()
                } catch (_: InterruptedException) {
                    return
                } catch (error: Exception) {
                    classify(error)
                } finally {
                    synchronized(lock) {
                        opening?.cancel(true)
                        opening = null
                        current = null
                    }
                    channel.fail(Failure.STOPPED)
                }
                if (stopped.get()) return
                lastFailure = failure
                state = State.FAILED
                record(Direction.LOCAL, null, null, failure)
                if (failure !in setOf(Failure.TIMEOUT, Failure.TRANSPORT)) break
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            ready.completeExceptionally(WireFailure(lastFailure ?: Failure.STOPPED))
        }
    }

    private class Pending(val op: Op) {
        val reply = CompletableFuture<Envelope>()
        var deadline: ScheduledFuture<*>? = null
    }

    private inner class Channel : WebSocket.Listener {
        private val monitor = Any()
        private val pending = mutableMapOf<Int, Pending>()
        private val text = StringBuilder()
        private var bytes = 0
        private var fragmentTimer: ScheduledFuture<*>? = null
        private var pong: CompletableFuture<Unit>? = null
        val finished = CompletableFuture<Failure>()
        val closed = CompletableFuture<Unit>()
        @Volatile var socket: WebSocket? = null
            private set

        override fun onOpen(webSocket: WebSocket) {
            socket = webSocket
            if (stopped.get() || finished.isDone) webSocket.abort() else webSocket.request(1)
        }

        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            try {
                val complete = synchronized(monitor) {
                    if (finished.isDone) return null
                    bytes += Wire.byteCount(data)
                    if (bytes > Wire.MAX_BYTES) throw WireFailure(Failure.SIZE)
                    text.append(data)
                    if (last) {
                        fragmentTimer?.cancel(false)
                        fragmentTimer = null
                        text.toString().also { text.setLength(0); bytes = 0 }
                    } else {
                        if (fragmentTimer == null) fragmentTimer = timer.schedule(
                            { fail(Failure.TIMEOUT) }, timeoutMs, TimeUnit.MILLISECONDS
                        )
                        null
                    }
                }
                if (complete != null) receive(Wire.decode(complete), Wire.byteCount(complete))
                if (!finished.isDone) webSocket.request(1)
            } catch (error: Exception) {
                fail(classify(error))
            }
            return null
        }

        override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            fail(Failure.JSON)
            return null
        }

        // JDK automatically sends the control pong when it receives a ping.
        override fun onPong(webSocket: WebSocket, message: ByteBuffer): CompletionStage<*>? {
            val probe = synchronized(monitor) {
                if (message.remaining() == 1 && message.get().toInt() == 42) pong else null
            }
            probe?.complete(Unit)
            webSocket.request(1)
            return null
        }

        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            closed.complete(Unit)
            if (!stopped.get()) fail(if (statusCode in listOf(1000, 1001, 1006, 1011)) Failure.TRANSPORT else Failure.REMOTE)
            return null
        }

        override fun onError(webSocket: WebSocket, error: Throwable) {
            closed.complete(Unit)
            fail(classify(error))
        }

        fun request(op: Op, payload: JsonObject): CompletableFuture<Envelope> {
            val id = ids.updateAndGet { if (it == Int.MAX_VALUE) 1 else it + 1 }
            val encoded = try { Wire.encode(Envelope(Command.REQUEST, id, op, payload)) }
            catch (error: WireFailure) { return failed(error.category) }
            val item = Pending(op)
            synchronized(monitor) {
                if (finished.isDone || stopped.get()) return failed(Failure.STOPPED)
                if (pending.size >= 16) return failed(Failure.CAPACITY)
                pending[id] = item
                item.deadline = timer.schedule({
                    val expired = synchronized(monitor) { pending.remove(id) }
                    if (expired != null) {
                        record(Direction.LOCAL, op, null, Failure.TIMEOUT)
                        expired.reply.completeExceptionally(WireFailure(Failure.TIMEOUT))
                        fail(Failure.TIMEOUT)
                    }
                }, timeoutMs, TimeUnit.MILLISECONDS)
                val task = Runnable {
                    if (synchronized(monitor) { pending[id] !== item || finished.isDone }) return@Runnable
                    try {
                        requireNotNull(socket).sendText(encoded, true).get(timeoutMs, TimeUnit.MILLISECONDS)
                        record(Direction.OUT, op, Wire.byteCount(encoded), null)
                    } catch (error: Exception) {
                        fail(classify(error))
                    }
                }
                try {
                    writer.execute(task)
                } catch (_: RejectedExecutionException) {
                    pending.remove(id)
                    item.deadline?.cancel(false)
                    return failed(Failure.CAPACITY)
                }
                item.reply.whenComplete { _, _ ->
                    if (item.reply.isCancelled) synchronized(monitor) {
                        pending.remove(id)
                        item.deadline?.cancel(false)
                        writer.remove(task)
                    }
                }
            }
            return item.reply
        }

        fun ping(): CompletableFuture<Unit> = synchronized(monitor) {
            if (finished.isDone || stopped.get()) return failed(Failure.STOPPED)
            if (pong != null) return failed(Failure.CAPACITY)
            val probe = CompletableFuture<Unit>()
            pong = probe
            val deadline = timer.schedule({
                if (probe.completeExceptionally(WireFailure(Failure.TIMEOUT))) fail(Failure.TIMEOUT)
            }, timeoutMs, TimeUnit.MILLISECONDS)
            probe.whenComplete { _, _ ->
                deadline.cancel(false)
                synchronized(monitor) { if (pong === probe) pong = null }
            }
            try {
                writer.execute {
                    if (!probe.isDone && !finished.isDone) {
                        try {
                            requireNotNull(socket).sendPing(ByteBuffer.wrap(byteArrayOf(42)))
                                .get(timeoutMs, TimeUnit.MILLISECONDS)
                        } catch (error: Exception) {
                            fail(classify(error))
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                probe.completeExceptionally(WireFailure(Failure.CAPACITY))
            }
            probe
        }

        private fun receive(frame: Envelope, size: Int) {
            if (frame.cmd == Command.EVENT) {
                if (frame.op != Op.MESSAGE) throw WireFailure(Failure.JSON)
                if (!events.offer(frame)) throw WireFailure(Failure.CAPACITY)
                record(Direction.IN, frame.op, size, null)
                return
            }
            if (frame.cmd !in setOf(Command.REPLY, Command.ERROR)) throw WireFailure(Failure.JSON)
            val item = synchronized(monitor) {
                val match = pending[frame.seq] ?: return
                if (match.op != frame.op) throw WireFailure(Failure.JSON)
                pending.remove(frame.seq)
                match
            }
            item.deadline?.cancel(false)
            val failure = Failure.REMOTE.takeIf { frame.cmd == Command.ERROR }
            record(Direction.IN, frame.op, size, failure)
            if (failure == null) item.reply.complete(frame)
            else item.reply.completeExceptionally(WireFailure(failure))
        }

        fun fail(failure: Failure) {
            val outcome = if (stopped.get()) Failure.STOPPED else failure
            val abandoned = synchronized(monitor) {
                if (!finished.complete(outcome)) return
                fragmentTimer?.cancel(false)
                pong?.completeExceptionally(WireFailure(outcome))
                pending.values.toList().also { pending.clear() }
            }
            socket?.abort()
            abandoned.forEach {
                it.deadline?.cancel(false)
                it.reply.completeExceptionally(WireFailure(outcome))
            }
        }

        fun stopRequests() {
            val abandoned = synchronized(monitor) {
                pending.values.toList().also { pending.clear() }
            }
            abandoned.forEach {
                it.deadline?.cancel(false)
                it.reply.completeExceptionally(WireFailure(Failure.STOPPED))
            }
        }
    }

    private fun record(direction: Direction, op: Op?, bytes: Int?, failure: Failure?) {
        runCatching { log(Entry(Instant.now(), direction, op, bytes, failure)) }
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        state = State.STOPPING
        val channel = synchronized(lock) {
            opening?.cancel(true)
            current
        }
        channel?.stopRequests()
        val socket = channel?.socket
        if (socket != null && !socket.isOutputClosed) {
            runCatching {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(300, TimeUnit.MILLISECONDS)
                channel.closed.get(300, TimeUnit.MILLISECONDS)
            }
        }
        channel?.fail(Failure.STOPPED)
        supervisor.interrupt()
        supervisor.join(3_000)
        writer.shutdownNow()
        timer.shutdownNow()
        io.shutdownNow()
        check(listOf(writer, timer, io).all { it.awaitTermination(3, TimeUnit.SECONDS) } && !supervisor.isAlive)
        events.clear()
        ready.completeExceptionally(WireFailure(Failure.STOPPED))
        state = State.STOPPED
    }

    private fun classify(error: Throwable): Failure {
        val causes = generateSequence(error) { it.cause }.take(12).toList()
        return causes.filterIsInstance<WireFailure>().firstOrNull()?.category ?: when {
            causes.any { it is SSLException } -> Failure.TLS
            causes.any { it is TimeoutException || it is java.net.http.HttpTimeoutException } -> Failure.TIMEOUT
            causes.any { it is java.net.http.WebSocketHandshakeException } -> Failure.REMOTE
            causes.any { it is java.net.ProtocolException } -> Failure.JSON
            else -> Failure.TRANSPORT
        }
    }

    private fun <T> failed(failure: Failure): CompletableFuture<T> =
        CompletableFuture.failedFuture(WireFailure(failure))
}
