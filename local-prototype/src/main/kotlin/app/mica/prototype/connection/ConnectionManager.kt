package app.mica.prototype.connection

import app.mica.prototype.diagnostics.*
import app.mica.prototype.protocol.*
import app.mica.prototype.transport.TlsTransport
import java.io.Closeable
import java.io.IOException
import java.net.Socket
import java.net.Proxy
import java.net.SocketTimeoutException
import java.time.Instant
import java.util.concurrent.*
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

enum class State { DISCONNECTED, CONNECTING, CONNECTED, ACTIVE, ERROR, RECONNECTING, STOPPING, STOPPED }
class ConnectionFailure(val outcome: Outcome) : IOException(outcome.name)

class ConnectionManager(
    private val context: SSLContext,
    private val port: Int,
    private val peerName: String = "localhost",
    private val log: OperationLog = OperationLog.silent,
    private val connectTimeout: Int = 1_500,
    private val requestTimeout: Long = 1_500,
    private val retryDelay: Long = 150
) : Closeable {
    private class Pending(val operation: Operation) {
        val result = CompletableFuture<String>()
        val started = System.nanoTime()
        var deadline: ScheduledFuture<*>? = null
    }

    private val lock = Any()
    private val pending = mutableMapOf<Int, Pending>()
    private val events = ArrayBlockingQueue<String>(64)
    private val timers = ScheduledThreadPoolExecutor(1) { Thread(it, "mica-timeout") }.apply {
        removeOnCancelPolicy = true
    }
    private val writer = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(16), { Thread(it, "mica-writer") }
    )
    private val supervisor = Thread(::runConnection, "mica-reader")
    private val ready = CompletableFuture<Unit>()
    private var socket: Socket? = null
    private var transport: TlsTransport? = null
    private var nextId = 2
    private var closed = false

    @Volatile var state = State.DISCONNECTED
        private set
    @Volatile var lastFailure: Outcome? = null
        private set

    fun start(): CompletableFuture<Unit> = synchronized(lock) {
        check(!closed && state == State.DISCONNECTED)
        state = State.CONNECTING
        supervisor.start()
        ready.copy()
    }

    fun request(operation: Operation, text: String = ""): CompletableFuture<String> {
        val bytes = try { FrameCodec.encode(text) } catch (error: ProtocolFailure) {
            return CompletableFuture.failedFuture(error)
        }
        synchronized(lock) {
            val channel = transport
            if (state != State.ACTIVE || channel == null) return failed(Outcome.TRANSPORT)
            if (pending.size >= 16) return failed(Outcome.CAPACITY)
            val id = nextId
            nextId = if (id == Int.MAX_VALUE) 2 else id + 1
            val item = Pending(operation)
            pending[id] = item
            item.deadline = timers.schedule({ timeout(id, item) }, requestTimeout, TimeUnit.MILLISECONDS)
            val task = Runnable {
                if (synchronized(lock) { pending[id] !== item || transport !== channel }) return@Runnable
                try {
                    FrameCodec.write(channel.output, Frame(Kind.REQUEST, operation, id), bytes)
                    record(Direction.OUT, operation, FrameCodec.HEADER + bytes.size, null, Outcome.OK)
                } catch (_: IOException) {
                    synchronized(lock) { if (transport === channel) socket?.close() }
                }
            }
            try {
                writer.execute(task)
            } catch (_: RejectedExecutionException) {
                pending.remove(id)
                item.deadline?.cancel(false)
                return failed(Outcome.CAPACITY)
            }
            item.result.whenComplete { _, _ ->
                if (item.result.isCancelled) synchronized(lock) {
                    if (pending[id] === item) pending.remove(id)
                    item.deadline?.cancel(false)
                    writer.remove(task)
                }
            }
            return item.result
        }
    }

    fun nextEvent(waitMillis: Long): String? = events.poll(waitMillis, TimeUnit.MILLISECONDS)

    private fun timeout(id: Int, item: Pending) {
        synchronized(lock) {
            if (pending[id] !== item) return
            pending.remove(id)
            socket?.close()
        }
        complete(item, null, Outcome.TIMEOUT)
    }

    private fun runConnection() {
        try {
            for (attempt in 0..2) {
                val raw = synchronized(lock) {
                    if (closed) return
                    state = if (attempt == 0) State.CONNECTING else State.RECONNECTING
                    Socket(Proxy.NO_PROXY).also { socket = it }
                }
                var outcome = Outcome.TRANSPORT
                try {
                    if (attempt > 0) Thread.sleep(retryDelay * attempt)
                    TlsTransport.connect(context, raw, port, peerName, connectTimeout).use { channel ->
                        synchronized(lock) {
                            if (closed) return
                            state = State.CONNECTED
                        }
                        FrameCodec.write(channel.output, Frame(Kind.REQUEST, Operation.OPEN, 1))
                        val hello = channel.readFrame(connectTimeout)
                        if (hello != Frame(Kind.REPLY, Operation.OPEN, 1, "ready")) throw ProtocolFailure()
                        synchronized(lock) {
                            if (closed) return
                            transport = channel
                            state = State.ACTIVE
                        }
                        ready.complete(Unit)
                        while (true) receive(channel.readFrame(connectTimeout, allowIdle = true))
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                } catch (error: IOException) {
                    outcome = when (error) {
                        is SSLException -> Outcome.TLS
                        is ProtocolFailure -> Outcome.PROTOCOL
                        is SocketTimeoutException -> Outcome.TIMEOUT
                        is ConnectionFailure -> error.outcome
                        else -> Outcome.TRANSPORT
                    }
                } finally {
                    runCatching { raw.close() }
                    val unfinished = synchronized(lock) {
                        transport = null
                        socket = null
                        if (!closed) {
                            state = State.ERROR
                            lastFailure = outcome
                        }
                        drainPending()
                    }
                    unfinished.forEach { complete(it, null, if (state == State.STOPPING) Outcome.STOPPED else outcome) }
                }
                if (synchronized(lock) { closed }) return
                record(Direction.LOCAL, null, null, null, outcome)
                if (outcome !in setOf(Outcome.TRANSPORT, Outcome.TIMEOUT)) break
            }
        } finally {
            ready.completeExceptionally(ConnectionFailure(lastFailure ?: Outcome.STOPPED))
        }
    }

    private fun receive(frame: Frame) {
        if (frame.kind == Kind.EVENT) {
            if (frame.operation != Operation.MESSAGE) throw ProtocolFailure()
            if (!events.offer(frame.text)) throw ConnectionFailure(Outcome.CAPACITY)
            record(Direction.IN, frame.operation, FrameCodec.HEADER + FrameCodec.encode(frame.text).size, null, Outcome.OK)
            return
        }
        if (frame.kind != Kind.REPLY && frame.kind != Kind.ERROR) throw ProtocolFailure()
        val item = synchronized(lock) {
            val match = pending[frame.id] ?: return
            if (match.operation != frame.operation) throw ProtocolFailure()
            pending.remove(frame.id)
            match
        }
        complete(item, frame.text, if (frame.kind == Kind.REPLY) Outcome.OK else Outcome.SERVER)
    }

    private fun complete(item: Pending, text: String?, outcome: Outcome) {
        item.deadline?.cancel(false)
        val bytes = text?.let { FrameCodec.HEADER + FrameCodec.encode(it).size }
        record(Direction.IN, item.operation, bytes, (System.nanoTime() - item.started) / 1000, outcome)
        if (outcome == Outcome.OK) item.result.complete(requireNotNull(text))
        else item.result.completeExceptionally(ConnectionFailure(outcome))
    }

    private fun record(direction: Direction, operation: Operation?, bytes: Int?, micros: Long?, outcome: Outcome) {
        runCatching { log.record(LogEntry(Instant.now(), direction, operation, bytes, micros, outcome)) }
    }

    private fun drainPending(): List<Pending> = pending.values.toList().also { pending.clear() }
    private fun failed(outcome: Outcome): CompletableFuture<String> =
        CompletableFuture.failedFuture(ConnectionFailure(outcome))

    override fun close() {
        val unfinished = synchronized(lock) {
            if (closed) return
            closed = true
            state = State.STOPPING
            runCatching { socket?.close() }
            drainPending()
        }
        ready.completeExceptionally(ConnectionFailure(Outcome.STOPPED))
        if (Thread.currentThread() !== supervisor) supervisor.interrupt()
        writer.shutdownNow()
        timers.shutdownNow()
        unfinished.forEach { complete(it, null, Outcome.STOPPED) }
        if (Thread.currentThread() !== supervisor) supervisor.join(3_000)
        check(Thread.currentThread().name == "mica-writer" || writer.awaitTermination(3, TimeUnit.SECONDS))
        check(Thread.currentThread().name == "mica-timeout" || timers.awaitTermination(3, TimeUnit.SECONDS))
        check(Thread.currentThread() === supervisor || !supervisor.isAlive)
        events.clear()
        state = State.STOPPED
    }
}
