package app.mica.prototype.transport

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import app.mica.prototype.protocol.Frame
import app.mica.prototype.protocol.FrameCodec
import java.util.concurrent.TimeUnit

object TestTls {
    val loopback: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    private fun store(path: Path, password: CharArray) =
        KeyStore.getInstance("PKCS12").apply { Files.newInputStream(path).use { load(it, password) } }

    fun client(trustStore: Path, password: CharArray): SSLContext {
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        trust.init(store(trustStore, password))
        return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
    }

    fun server(keyStore: Path, password: CharArray): SSLContext {
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(store(keyStore, password), password)
        return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
    }
}

class TlsTransport private constructor(private val socket: SSLSocket) : Closeable {
    private val buffered = BufferedInputStream(socket.inputStream)
    private var deadline = 0L
    private val input = DataInputStream(object : FilterInputStream(buffered) {
        override fun read(): Int {
            applyDeadline()
            return super.read()
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            applyDeadline()
            return super.read(bytes, offset, length)
        }
    })
    val output = DataOutputStream(BufferedOutputStream(socket.outputStream))

    fun readFrame(timeout: Int, allowIdle: Boolean = false): Frame {
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.toLong())
        if (allowIdle) {
            socket.soTimeout = 0
            buffered.mark(1)
            if (buffered.read() == -1) throw java.io.EOFException()
            buffered.reset()
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout.toLong())
        }
        return FrameCodec.read(input)
    }

    private fun applyDeadline() {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) throw SocketTimeoutException()
        val millis = TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1).toInt()
        if (socket.soTimeout != millis) socket.soTimeout = millis
    }

    override fun close() = socket.close()

    companion object {
        fun connect(context: SSLContext, raw: Socket, port: Int, peerName: String, timeout: Int): TlsTransport {
            require(peerName == "localhost" || peerName == "127.0.0.1")
            raw.connect(InetSocketAddress(TestTls.loopback, port), timeout)
            val tls = context.socketFactory.createSocket(raw, peerName, port, true) as SSLSocket
            tls.soTimeout = timeout
            tls.sslParameters = tls.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                serverNames = emptyList()
            }
            tls.startHandshake()
            return TlsTransport(tls)
        }
    }
}
