package mica.network

import mica.protocol.Limits
import mica.protocol.ProtocolLog
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object KolibriNative {
    init { System.loadLibrary("mica_kolibri") }
    external fun create(): Long
    external fun connect(id: Long): Int
    external fun send(id: Long, frame: ByteArray): Int
    external fun receive(id: Long): ByteArray?
    external fun close(id: Long)
}

internal class KolibriTransport internal constructor(private val id: Long, private val start: (Long) -> Int = KolibriNative::connect) : WireTransport {
    companion object {
        fun network(confirmed: Boolean): Network {
            require(confirmed)
            val id = KolibriNative.create()
            if (id == 0L) throw NetworkFailure(NetworkProblem.CAPACITY)
            return Network(KolibriTransport(id), ProtocolLog {}, MaxMobileContract())
        }
    }

    private val closed = AtomicBoolean()
    private val started = AtomicBoolean()
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(Limits.PENDING))
    private val pending = mutableSetOf<CompletableFuture<Unit>>()
    @Volatile private var listener: TransportListener? = null

    override fun connect(listener: TransportListener) {
        check(started.compareAndSet(false, true))
        this.listener = listener
        if (start(id) == 0) {
            close()
            throw NetworkFailure(NetworkProblem.TRANSPORT)
        }
        Thread({
            try {
                while (!closed.get()) {
                    val frame = KolibriNative.receive(id) ?: break
                    listener.binary(frame)
                }
            } finally { abort(NetworkProblem.TRANSPORT) }
        }, "mica-kolibri-reader").start()
    }

    override fun send(bytes: ByteArray): CompletableFuture<Unit> = synchronized(pending) {
        if (closed.get()) return@synchronized CompletableFuture.failedFuture(NetworkFailure(NetworkProblem.CLOSED))
        if (bytes.size !in Limits.HEADER..Limits.PACKET) return@synchronized CompletableFuture.failedFuture(NetworkFailure(NetworkProblem.SIZE))
        if (pending.size >= Limits.PENDING) return@synchronized CompletableFuture.failedFuture(NetworkFailure(NetworkProblem.CAPACITY))
        val task = CompletableFuture<Unit>()
        val frame = bytes.copyOf()
        pending.add(task)
        task.whenComplete { _, _ -> synchronized(pending) { pending.remove(task) } }
        writer.execute {
            try {
                if (KolibriNative.send(id, frame) == 1) task.complete(Unit)
                else abort(NetworkProblem.TRANSPORT)
            } finally { frame.fill(0) }
        }
        task
    }

    override fun ping() = CompletableFuture.failedFuture<Unit>(NetworkFailure(NetworkProblem.FORMAT))
    override fun abort(problem: NetworkProblem) = finish(problem)
    override fun close() = finish(null)

    private fun finish(problem: NetworkProblem?) {
        val tasks = synchronized(pending) {
            if (!closed.compareAndSet(false, true)) return
            KolibriNative.close(id)
            writer.shutdownNow()
            pending.toList()
        }
        tasks.forEach { it.completeExceptionally(NetworkFailure(problem ?: NetworkProblem.CLOSED)) }
        if (problem != null) listener?.failed(problem)
    }
}

