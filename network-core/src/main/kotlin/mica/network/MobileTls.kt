package mica.network

import mica.protocol.Limits
import mica.protocol.PacketCodec
import mica.protocol.PacketException
import java.io.EOFException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.*
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

internal class MobileTarget private constructor(val host: String, val port: Int, val trust: SSLContext) {
    companion object {
        fun real(confirmed: Boolean): MobileTarget {
            require(confirmed)
            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            factory.init(null as KeyStore?)
            val anchors = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
            factory.trustManagers.filterIsInstance<X509TrustManager>().single().acceptedIssuers
                .forEachIndexed { index, cert -> anchors.setCertificateEntry("default-$index", cert) }
            val root = checkNotNull(MobileTarget::class.java.getResourceAsStream("/mica/trust/russian-root.der")).use {
                CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
            }
            root.checkValidity()
            anchors.setCertificateEntry("mica-api2", root)
            factory.init(anchors)
            val context = SSLContext.getInstance("TLS").apply { init(null, factory.trustManagers, null) }
            return MobileTarget("api2.oneme.ru", 443, context)
        }

        fun local(port: Int, trust: SSLContext, name: String = "127.0.0.1"): MobileTarget {
            require(port in 1..65535 && name in setOf("127.0.0.1", "localhost"))
            return MobileTarget(name, port, trust)
        }
    }
}

internal class MobileTls(
    private val target: MobileTarget,
    private val timeoutMs: Int = 10_000
) : WireTransport {
    private val lock = Any()
    private val writer = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(Limits.PENDING), { Thread(it, "mica-mobile-writer") })
    private val deadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "mica-mobile-deadline") }
        .apply { removeOnCancelPolicy = true }
    private val pending = mutableSetOf<CompletableFuture<Unit>>()
    private var raw: Socket? = null
    private var tls: SSLSocket? = null
    private var listener: TransportListener? = null
    private var closed = false
    @Volatile var tcpEstablished = false
        private set
    @Volatile var tlsEstablished = false
        private set

    @Volatile var diagnostic = ""
        private set

    override fun connect(listener: TransportListener) {
        val socket = synchronized(lock) {
            check(!closed && this.listener == null)
            this.listener = listener
            Socket(Proxy.NO_PROXY).also { raw = it }
        }
        var stage = NetworkProblem.DNS
        try {
            val address = if (target.host in setOf("localhost", "127.0.0.1")) {
                InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            } else {
                InetAddress.getByName(target.host)
            }
            stage = NetworkProblem.TCP
            socket.connect(InetSocketAddress(address, target.port), timeoutMs)
            tcpEstablished = true
            stage = NetworkProblem.TLS
            val secured = target.trust.socketFactory.createSocket(socket, target.host, target.port, true) as SSLSocket
            synchronized(lock) {
                if (closed) {
                    secured.close()
                    throw NetworkFailure(NetworkProblem.CLOSED)
                }
                tls = secured
            }
            secured.sslParameters = secured.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            secured.soTimeout = timeoutMs
            secured.startHandshake()
            tlsEstablished = true
            Thread({ readPackets(secured, listener) }, "mica-mobile-reader").start()
        } catch (error: Exception) {
            diagnostic = stage.name + "." + generateSequence<Throwable>(error) { it.cause }.take(6).joinToString(".") { it.javaClass.simpleName }
            val issue = when (error) {
                is NetworkFailure -> error.problem
                is UnknownHostException -> NetworkProblem.DNS
                else -> stage
            }
            abort(issue)
            throw NetworkFailure(issue)
        }
    }

    private fun readPackets(socket: SSLSocket, listener: TransportListener) {
        try {
            val input = socket.inputStream
            val header = ByteArray(Limits.HEADER)
            while (true) {
                socket.soTimeout = 0 // Idle is bounded by the caller's operation timeout.
                val first = input.read()
                if (first < 0) throw EOFException()
                header[0] = first.toByte()
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
                fun readTo(bytes: ByteArray, start: Int) {
                    var offset = start
                    while (offset < bytes.size) {
                        val remaining = deadline - System.nanoTime()
                        if (remaining <= 0) throw SocketTimeoutException()
                        socket.soTimeout = TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1).toInt()
                        val n = input.read(bytes, offset, bytes.size - offset)
                        if (n < 0) throw PacketException(mica.protocol.Problem.TRUNCATED)
                        offset += n
                    }
                }
                readTo(header, 1)
                val length = PacketCodec.payloadLength(header)
                val packet = header.copyOf(Limits.HEADER + length)
                readTo(packet, Limits.HEADER)
                listener.binary(packet)
            }
        } catch (error: Exception) {
            abort(when (error) {
                is PacketException -> category(error.problem)
                is SocketTimeoutException -> NetworkProblem.TIMEOUT
                else -> NetworkProblem.TRANSPORT
            })
        }
    }

    override fun send(bytes: ByteArray): CompletableFuture<Unit> = synchronized(lock) {
        val socket = tls
        if (closed || socket == null || !tlsEstablished) return@synchronized failed(NetworkProblem.CLOSED)
        if (bytes.size > Limits.PACKET) return@synchronized failed(NetworkProblem.SIZE)
        if (pending.size >= Limits.PENDING) return@synchronized failed(NetworkProblem.CAPACITY)
        val copy = bytes.copyOf()
        val future = CompletableFuture<Unit>()
        pending.add(future)
        future.whenComplete { _, _ -> synchronized(lock) { pending.remove(future) } }
        try {
            writer.execute {
                if (!future.isDone) {
                    val timeout = try {
                        deadlines.schedule({ abort(NetworkProblem.TIMEOUT) }, timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                    } catch (_: RejectedExecutionException) { return@execute }
                    try {
                        socket.outputStream.write(copy)
                        socket.outputStream.flush()
                        future.complete(Unit)
                    } catch (_: Exception) {
                        abort(NetworkProblem.TRANSPORT)
                    } finally { timeout.cancel(false) }
                }
            }
        } catch (_: RejectedExecutionException) {
            future.completeExceptionally(NetworkFailure(NetworkProblem.CAPACITY))
        }
        future
    }

    // TCP has no WebSocket control frames; the one-shot mobile client sends no keepalive.
    override fun ping(): CompletableFuture<Unit> = failed(NetworkProblem.FORMAT)
    override fun close() = release(null)
    override fun abort(problem: NetworkProblem) = release(problem)

    private fun release(problem: NetworkProblem?) {
        val snapshot = synchronized(lock) {
            if (closed) return
            closed = true
            Triple(raw, tls, pending.toList())
        }
        if (problem == null) runCatching { snapshot.second?.close() }
        runCatching { snapshot.first?.close() }
        if (problem != null) runCatching { snapshot.second?.close() }
        snapshot.third.forEach { it.completeExceptionally(NetworkFailure(problem ?: NetworkProblem.CLOSED)) }
        try { if (problem != null) listener?.failed(problem) }
        finally {
            writer.shutdownNow()
            deadlines.shutdownNow()
        }
    }

    private fun failed(problem: NetworkProblem) = CompletableFuture.failedFuture<Unit>(NetworkFailure(problem))
}
