package mica.network

import mica.protocol.Limits
import mica.protocol.Problem
import java.io.ByteArrayOutputStream
import java.net.ProxySelector
import java.net.http.HttpClient
import java.net.http.HttpTimeoutException
import java.net.http.WebSocket
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLParameters

enum class NetworkProblem { DNS, TCP, TRANSPORT, TLS, WEBSOCKET, APPLICATION_REJECTED, TIMEOUT, SIZE, FORMAT, COMPRESSION, CAPACITY, CLOSED }
enum class SessionReplyKind { NOT_FOUND, SERVER_ERROR, ERROR_IN_SUCCESS, AMBIGUOUS_ERROR_FIELD }
enum class SessionErrorCode { FAIL_LOGIN_TOKEN, APP_ID_REQUIRED }
data class SessionReplyDetail(
    val kind: SessionReplyKind,
    val code: SessionErrorCode?,
    val shape: String,
    internal val terminalCode: String?,
    internal val command: Int,
    internal val opcode: Int,
    internal val messageDescription: String,
    internal val additionalFields: List<String>
) {
    internal fun terminalSummary(): String {
        val description = when (kind) {
            SessionReplyKind.NOT_FOUND -> "Server returned not found for sessionInit."
            SessionReplyKind.SERVER_ERROR -> "Server returned an error for sessionInit."
            SessionReplyKind.ERROR_IN_SUCCESS -> "Success response carried an error field."
            SessionReplyKind.AMBIGUOUS_ERROR_FIELD -> "Success response carried an empty or ambiguous error field."
        }
        return "cmd=$command opcode=$opcode code=${terminalCode ?: code?.name ?: "unavailable"} " +
            "message=$messageDescription additionalFields=${additionalFields.size} result=${kind.name}. $description"
    }

    fun summary(): String = listOfNotNull(kind.name, code?.name, shape).joinToString(" ")
    override fun toString(): String = summary()
}
class NetworkFailure(val problem: NetworkProblem, val httpStatus: Int? = null, val sessionReply: SessionReplyDetail? = null) : IllegalStateException(problem.name)

interface TransportListener {
    fun binary(bytes: ByteArray)
    fun text(value: String)
    fun failed(problem: NetworkProblem)
}

interface WireTransport : AutoCloseable {
    fun connect(listener: TransportListener)
    fun send(bytes: ByteArray): CompletableFuture<Unit>
    fun ping(): CompletableFuture<Unit>
    fun abort(problem: NetworkProblem)
}

private fun category(error: Throwable): NetworkProblem {
    val chain = generateSequence(error) { it.cause }.take(12).toList()
    return chain.filterIsInstance<NetworkFailure>().firstOrNull()?.problem ?: when {
        chain.any { it is SSLException } -> NetworkProblem.TLS
        chain.any { it is java.net.http.WebSocketHandshakeException } -> NetworkProblem.WEBSOCKET
        chain.any { it is java.net.UnknownHostException || it is java.nio.channels.UnresolvedAddressException } -> NetworkProblem.DNS
        chain.any { it is java.net.ConnectException } -> NetworkProblem.TCP
        chain.any { it is TimeoutException || it is HttpTimeoutException } -> NetworkProblem.TIMEOUT
        else -> NetworkProblem.TRANSPORT
    }
}

internal fun category(problem: Problem) = when (problem) {
    Problem.SIZE, Problem.DEPTH -> NetworkProblem.SIZE
    Problem.COMPRESSION -> NetworkProblem.COMPRESSION
    else -> NetworkProblem.FORMAT
}

class LoopbackWss(trust: SSLContext, port: Int, timeout: Long = 1500) :
    WireTransport by JdkWss(WssTarget.local(port, trust), timeout)

/** JVM adapter. Transport configuration has no protocol or authorization fields. */
internal class JdkWss(private val target: WssTarget, private val timeout: Long = 1500) : WireTransport {
    private val httpWorkers = Executors.newFixedThreadPool(2) { Thread(it, "mica-net-http") }
    private val writer = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(Limits.PENDING),
        { Thread(it, "mica-net-write") }
    )
    private val clock = ScheduledThreadPoolExecutor(1) { Thread(it, "mica-net-clock") }.apply {
        removeOnCancelPolicy = true
    }
    private val http = HttpClient.newBuilder().executor(httpWorkers).sslContext(target.trust)
        .sslParameters(SSLParameters().apply { endpointIdentificationAlgorithm = "HTTPS" })
        .proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofMillis(timeout)).build()
    private val stopped = AtomicBoolean()
    private val lock = Any()
    private val peerClosed = CompletableFuture<Unit>()
    private val outstanding = mutableSetOf<CompletableFuture<Unit>>()
    private var connecting: CompletableFuture<WebSocket>? = null
    private var socket: WebSocket? = null
    private var probe: CompletableFuture<Unit>? = null
    private var notify: TransportListener? = null

    override fun connect(listener: TransportListener) {
        val open = synchronized(lock) {
            check(!stopped.get() && notify == null)
            notify = listener
            http.newWebSocketBuilder().connectTimeout(Duration.ofMillis(timeout))
                .apply { target.userAgent?.let { header("User-Agent", it) } }
                .buildAsync(target.uri, Incoming(listener)).also { connecting = it }
        }
        try {
            open.get(timeout, TimeUnit.MILLISECONDS)
        } catch (error: Exception) {
            val problem = category(error)
            val status = generateSequence<Throwable>(error) { it.cause }.take(12)
                .filterIsInstance<java.net.http.WebSocketHandshakeException>().firstOrNull()?.response?.statusCode()
            release(problem, graceful = false)
            throw NetworkFailure(problem, status)
        }
    }

    override fun send(bytes: ByteArray): CompletableFuture<Unit> {
        if (bytes.size > Limits.PACKET) return failed(NetworkProblem.SIZE)
        val copy = bytes.copyOf()
        return enqueue { ws -> ws.sendBinary(ByteBuffer.wrap(copy), true) }
    }

    override fun ping(): CompletableFuture<Unit> {
        synchronized(lock) {
            if (stopped.get()) return failed(NetworkProblem.CLOSED)
            if (probe != null) return failed(NetworkProblem.CAPACITY)
            val result = CompletableFuture<Unit>()
            probe = result
            val limit = clock.schedule({
                if (result.completeExceptionally(NetworkFailure(NetworkProblem.TIMEOUT))) abort(NetworkProblem.TIMEOUT)
            }, timeout, TimeUnit.MILLISECONDS)
            result.whenComplete { _, _ ->
                limit.cancel(false)
                synchronized(lock) { if (probe === result) probe = null }
            }
            enqueue { ws -> ws.sendPing(ByteBuffer.wrap(byteArrayOf(0x4d))) }.whenComplete { _, error ->
                if (error != null) result.completeExceptionally(error)
            }
            return result
        }
    }

    private fun enqueue(action: (WebSocket) -> CompletableFuture<WebSocket>): CompletableFuture<Unit> =
        synchronized(lock) {
            val ws = socket ?: return failed(NetworkProblem.CLOSED)
            if (stopped.get()) return failed(NetworkProblem.CLOSED)
            val result = CompletableFuture<Unit>()
            outstanding.add(result)
            result.whenComplete { _, _ -> synchronized(lock) { outstanding.remove(result) } }
            try {
                writer.execute {
                    if (!result.isDone && !stopped.get()) {
                        try {
                            action(ws).get(timeout, TimeUnit.MILLISECONDS)
                            result.complete(Unit)
                        } catch (error: Exception) {
                            val problem = category(error)
                            result.completeExceptionally(NetworkFailure(problem))
                            if (!stopped.get()) abort(problem)
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                result.completeExceptionally(NetworkFailure(NetworkProblem.CAPACITY))
            }
            result
        }

    private fun failed(problem: NetworkProblem) = CompletableFuture.failedFuture<Unit>(NetworkFailure(problem))

    private inner class Incoming(private val receiver: TransportListener) : WebSocket.Listener {
        private val buffer = ByteArrayOutputStream()
        private val string = StringBuilder()
        private var textBytes = 0
        private var timer: ScheduledFuture<*>? = null
        private var generation = 0L

        override fun onOpen(webSocket: WebSocket) {
            synchronized(lock) {
                if (stopped.get()) { webSocket.abort(); return }
                socket = webSocket
            }
            webSocket.request(1)
        }

        private fun more(last: Boolean) {
            synchronized(lock) {
                if (stopped.get()) return
                if (last) {
                    generation++
                    timer?.cancel(false)
                    timer = null
                } else if (timer == null) {
                    val current = ++generation
                    timer = clock.schedule({
                        val expired = synchronized(lock) { !stopped.get() && generation == current }
                        if (expired) abort(NetworkProblem.TIMEOUT)
                    }, timeout, TimeUnit.MILLISECONDS)
                }
            }
        }

        override fun onBinary(ws: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            if (stopped.get()) return null
            if (data.remaining() > Limits.PACKET - buffer.size()) {
                abort(NetworkProblem.SIZE)
                return null
            }
            buffer.write(ByteArray(data.remaining()).also { data.get(it) })
            more(last)
            if (last) {
                val message = buffer.toByteArray()
                buffer.reset()
                receiver.binary(message)
            }
            if (!stopped.get()) ws.request(1)
            return null
        }

        override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            if (stopped.get()) return null
            if (data.length > Limits.PACKET - textBytes) {
                abort(NetworkProblem.SIZE)
                return null
            }
            val bytes = utf8Size(data)
            if (bytes > Limits.PACKET - textBytes) {
                abort(NetworkProblem.SIZE)
                return null
            }
            textBytes += bytes
            string.append(data)
            more(last)
            if (last) {
                val message = string.toString()
                string.setLength(0)
                textBytes = 0
                receiver.text(message)
            }
            if (!stopped.get()) ws.request(1)
            return null
        }

        override fun onPong(ws: WebSocket, data: ByteBuffer): CompletionStage<*>? {
            if (data.remaining() == 1 && data.get().toInt() == 0x4d) {
                synchronized(lock) { probe }?.complete(Unit)
            }
            if (!stopped.get()) ws.request(1)
            return null
        }

        override fun onClose(ws: WebSocket, status: Int, reason: String): CompletionStage<*>? {
            peerClosed.complete(Unit)
            if (!stopped.get()) abort(NetworkProblem.TRANSPORT)
            return null
        }

        override fun onError(ws: WebSocket, error: Throwable) {
            peerClosed.complete(Unit)
            if (!stopped.get()) abort(category(error))
        }

        // JDK guarantees each listener callback receives a legal UTF-16 sequence.
        private fun utf8Size(data: CharSequence): Int {
            var bytes = 0
            var index = 0
            while (index < data.length) {
                val ch = data[index++]
                bytes += when {
                    ch.code < 0x80 -> 1
                    ch.code < 0x800 -> 2
                    ch.isHighSurrogate() -> { index++; 4 }
                    else -> 3
                }
            }
            return bytes
        }
    }

    override fun abort(problem: NetworkProblem) = release(problem, graceful = false)

    override fun close() = release(NetworkProblem.CLOSED, graceful = true)

    private fun release(problem: NetworkProblem, graceful: Boolean) {
        if (!stopped.compareAndSet(false, true)) return
        val (ws, pending, ping) = synchronized(lock) {
            connecting?.cancel(true)
            Triple(socket, outstanding.toList(), probe)
        }
        pending.forEach { it.completeExceptionally(NetworkFailure(problem)) }
        ping?.completeExceptionally(NetworkFailure(problem))
        if (graceful && ws != null && !ws.isOutputClosed) {
            runCatching {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "").get(300, TimeUnit.MILLISECONDS)
                peerClosed.get(300, TimeUnit.MILLISECONDS)
            }
        }
        ws?.abort()
        try {
            if (!graceful) notify?.failed(problem)
        } finally {
            writer.shutdownNow()
            clock.shutdownNow()
            httpWorkers.shutdownNow()
        }
    }
}
