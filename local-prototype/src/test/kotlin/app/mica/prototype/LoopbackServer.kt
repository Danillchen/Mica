package app.mica.prototype

import app.mica.prototype.protocol.*
import app.mica.prototype.transport.TestTls
import java.io.*
import java.net.SocketException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

class LoopbackServer(
    directory: Path,
    private val handle: (Peer, Int) -> Unit = { peer, _ -> peer.serve() },
    certificate: String = "server"
) : Closeable {
    private val context = TestTls.server(directory.resolve("$certificate.p12"), "changeit".toCharArray())
    private val listener = context.serverSocketFactory.createServerSocket(0, 8, TestTls.loopback) as SSLServerSocket
    val port: Int = listener.localPort
    val accepted = AtomicInteger()
    val closedConnections = AtomicInteger()
    @Volatile private var active: SSLSocket? = null
    @Volatile private var failure: Throwable? = null
    private val worker = Thread(::run, "mica-test-server").apply { start() }

    private fun run() {
        try {
            while (!listener.isClosed) {
                val socket = listener.accept() as SSLSocket
                active = socket
                val index = accepted.incrementAndGet()
                try {
                    socket.use {
                        if (listener.isClosed) return
                        socket.soTimeout = 5_000
                        socket.startHandshake()
                        val peer = Peer(socket)
                        check(peer.read() == Frame(Kind.REQUEST, Operation.OPEN, 1))
                        peer.write(Frame(Kind.REPLY, Operation.OPEN, 1, "ready"))
                        handle(peer, index)
                    }
                } catch (_: IOException) {
                    // Negative tests deliberately terminate TLS or close mid-frame.
                } finally {
                    active = null
                    closedConnections.incrementAndGet()
                }
            }
        } catch (error: Throwable) {
            if (error !is SocketException || !listener.isClosed) failure = error
        }
    }

    override fun close() {
        listener.close()
        active?.close()
        worker.interrupt()
        worker.join(3_000)
        check(!worker.isAlive) { "Local server worker still running" }
        failure?.let { throw AssertionError("Local server failed", it) }
    }

    class Peer(socket: SSLSocket) {
        private val input = DataInputStream(BufferedInputStream(socket.inputStream))
        val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
        fun read() = FrameCodec.read(input)
        fun write(frame: Frame) = FrameCodec.write(output, frame)
        fun reply(request: Frame, text: String = "") =
            write(Frame(Kind.REPLY, request.operation, request.id, text))
        fun event(text: String) = write(Frame(Kind.EVENT, Operation.MESSAGE, 0, text))

        fun serve() {
            while (true) {
                val request = read()
                when (request.operation) {
                    Operation.CHATS -> reply(request, "chat-1")
                    Operation.HISTORY -> reply(request, "synthetic history")
                    Operation.SEND -> {
                        reply(request, "accepted")
                        event("synthetic event")
                    }
                    Operation.READ, Operation.CLOSE -> reply(request, "ok")
                    else -> error("Unexpected synthetic operation")
                }
            }
        }
    }
}

fun main(args: Array<String>) {
    LoopbackServer(Path.of(args.single())).use { server ->
        println("Loopback port: ${server.port}. Press Enter to stop.")
        readlnOrNull()
    }
}
