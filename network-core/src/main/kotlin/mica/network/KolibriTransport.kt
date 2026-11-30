package mica.network

import mica.protocol.Limits
import mica.protocol.ProtocolLog
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object KolibriNative {
    init { System.loadLibrary("mica_kolibri") }
    external fun create(): Long
    external fun connect(id: Long): Int
    external fun send(id: Long, frame: ByteArray): Int
    external fun receive(id: Long): ByteArray?
    external fun diagnostic(id: Long): String
    external fun close(id: Long)
}

internal class KolibriTransport internal constructor(private val id: Long, private val start: (Long) -> Int = KolibriNative::connect) : WireTransport {
    companion object {
        fun network(confirmed: Boolean, report: (String) -> Unit = ::println): Network =
            network(confirmed, null, report)

        fun network(confirmed: Boolean, profile: DeviceProfile?, report: (String) -> Unit = ::println): Network {
            require(confirmed)
            val selectedProfile = profile ?: DeviceProfile.installed()
            val id = try { KolibriNative.create() } catch (error: LinkageError) {
                report("DLL_OR_JNI." + error.javaClass.simpleName)
                throw NetworkFailure(NetworkProblem.TRANSPORT)
            }
            report("DLL.OK")
            if (id == 0L) throw NetworkFailure(NetworkProblem.CAPACITY)
            report("NATIVE_SESSION.OK")
            return Network(KolibriTransport(id).also { it.report = report }, ProtocolLog {}, MaxMobileContract(selectedProfile))
        }
    }

    private var report: (String) -> Unit = {}
    private val closed = AtomicBoolean()
    private val started = AtomicBoolean()
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(Limits.PENDING))
    private val pending = mutableSetOf<CompletableFuture<Unit>>()
    @Volatile private var listener: TransportListener? = null

    private fun failureCategory(): NetworkProblem {
        val codes = KolibriNative.diagnostic(id).split(' ')
        return when {
            codes.any { it.endsWith(".TIMEOUT") } -> NetworkProblem.TIMEOUT
            codes.any { it.startsWith("CERTIFICATE.") && it != "CERTIFICATE.OK" ||
                it.startsWith("TLS.") && it != "TLS.OK" } -> NetworkProblem.TLS
            codes.any { it.startsWith("TCP.") && it != "TCP.OK" } -> NetworkProblem.TCP
            codes.any { it.startsWith("DNS.") && it !in setOf("DNS.OK", "DNS.START") } -> NetworkProblem.DNS
            "HEADER.SIZE_LIMIT" in codes -> NetworkProblem.SIZE
            "DECOMPRESS.INVALID_OR_LIMIT" in codes -> NetworkProblem.COMPRESSION
            codes.any { it in setOf("HEADER.INVALID", "MSGPACK.INVALID_OR_LIMIT", "SEND.INVALID_FRAME") } -> NetworkProblem.FORMAT
            else -> NetworkProblem.TRANSPORT
        }
    }

    override fun connect(listener: TransportListener) {
        check(started.compareAndSet(false, true))
        this.listener = listener
        if (start(id) == 0) {
            val problem = failureCategory()
            close()
            throw NetworkFailure(problem)
        }
        Thread({
            try {
                while (!closed.get()) {
                    val frame = KolibriNative.receive(id) ?: break
                    listener.binary(frame)
                }
            } finally { if (!closed.get()) abort(failureCategory()) }
        }, "mica-kolibri-reader").start()
    }

    override fun send(bytes: ByteArray): CompletableFuture<Unit> = synchronized(pending) {
        if (closed.get()) return@synchronized CompletableFuture.failedFuture(NetworkFailure(NetworkProblem.CLOSED))
        if (bytes.size !in Limits.HEADER..Limits.PACKET) return@synchronized CompletableFuture.failedFuture(NetworkFailure(NetworkProblem.SIZE))
        if (pending.size >= Limits.PENDING) return@synchronized CompletableFuture.failedFuture(NetworkFailure(NetworkProblem.CAPACITY))
        val task = CompletableFuture<Unit>()
        val write = QueuedWrite(bytes.copyOf(), task)
        pending.add(task)
        task.whenComplete { _, _ -> synchronized(pending) { pending.remove(task) } }
        try {
            writer.execute(write)
        } catch (_: RejectedExecutionException) {
            write.clear()
            task.completeExceptionally(NetworkFailure(NetworkProblem.CAPACITY))
        }
        task
    }

    private inner class QueuedWrite(
        private val frame: ByteArray,
        private val task: CompletableFuture<Unit>
    ) : Runnable {
        override fun run() {
            try {
                if (task.isDone || closed.get()) return
                if (KolibriNative.send(id, frame) == 1) task.complete(Unit)
                else if (!closed.get()) abort(failureCategory())
            } finally { clear() }
        }

        fun clear() { frame.fill(0) }
    }

    override fun ping() = CompletableFuture.failedFuture<Unit>(NetworkFailure(NetworkProblem.FORMAT))
    override fun abort(problem: NetworkProblem) = finish(problem)
    override fun close() = finish(null)

    private fun finish(problem: NetworkProblem?) {
        val tasks = synchronized(pending) {
            if (!closed.compareAndSet(false, true)) return
            val diagnostic = KolibriNative.diagnostic(id)
            KolibriNative.close(id)
            writer.shutdownNow().filterIsInstance<QueuedWrite>().forEach(QueuedWrite::clear)
            runCatching { report(diagnostic) }
            pending.toList()
        }
        tasks.forEach { it.completeExceptionally(NetworkFailure(problem ?: NetworkProblem.CLOSED)) }
        if (problem != null) listener?.failed(problem)
    }
}
