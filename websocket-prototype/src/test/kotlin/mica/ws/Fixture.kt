package mica.ws

import java.io.*
import java.net.InetAddress
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/** Bounded RFC 6455 server subset for loopback fixtures only. */
class Fixture(
    directory: Path,
    certificate: String = "server",
    private val script: (Peer, Int) -> Unit = { peer, _ -> peer.serve() }
) : Closeable {
    private val listener = TestTrust.server(directory.resolve("$certificate.p12"))
        .serverSocketFactory.createServerSocket(0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val port = listener.localPort
    val accepted = AtomicInteger()
    val disconnected = AtomicInteger()
    @Volatile private var active: SSLSocket? = null
    @Volatile private var error: Throwable? = null
    private val thread = Thread(::run, "mica-wss-fixture").apply { start() }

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
                        peer.upgrade()
                        val open = peer.read()
                        check(open.op == Op.OPEN)
                        peer.reply(open)
                        script(peer, index)
                    }
                } catch (_: IOException) {
                    // Tests intentionally close sockets, abandon frames and reject TLS.
                } finally {
                    active = null
                    disconnected.incrementAndGet()
                }
            }
        } catch (failure: Throwable) {
            if (!listener.isClosed || failure !is SocketException && failure !is InterruptedException) error = failure
        }
    }

    override fun close() {
        listener.close()
        active?.close()
        thread.interrupt()
        thread.join(3_000)
        check(!thread.isAlive)
        error?.let { throw AssertionError("Fixture failed", it) }
    }

    class Peer(socket: SSLSocket) {
        private val input = DataInputStream(BufferedInputStream(socket.inputStream))
        private val output = DataOutputStream(BufferedOutputStream(socket.outputStream))
        var receivedClose = false
            private set

        fun upgrade() {
            val bytes = ByteArrayOutputStream()
            var tail = 0
            while (tail != 0x0d0a0d0a) {
                check(bytes.size() < 8192)
                val next = input.readUnsignedByte()
                bytes.write(next)
                tail = (tail shl 8) or next
            }
            val lines = bytes.toString(Charsets.US_ASCII).split("\r\n")
            check(lines.first() == "GET /mica-test HTTP/1.1")
            val headers = lines.drop(1).filter { ':' in it }.associate {
                it.substringBefore(':').lowercase(Locale.ROOT) to it.substringAfter(':').trim()
            }
            check(headers["upgrade"].equals("websocket", ignoreCase = true))
            val key = requireNotNull(headers["sec-websocket-key"])
            check(Base64.getDecoder().decode(key).size == 16)
            val accept = MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
            output.write(
                ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: ${Base64.getEncoder().encodeToString(accept)}\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII)
            )
            output.flush()
        }

        fun receive(): Pair<Int, ByteArray> {
            val first = input.readUnsignedByte()
            check(first and 0xf0 == 0x80)
            val code = first and 15
            val second = input.readUnsignedByte()
            check(second and 128 != 0)
            val size = when (val length = second and 127) {
                126 -> input.readUnsignedShort().toLong()
                127 -> input.readLong()
                else -> length.toLong()
            }
            check(size in 0..(if (code >= 8) 125L else Wire.MAX_BYTES.toLong()))
            val mask = ByteArray(4).also { input.readFully(it) }
            val payload = ByteArray(size.toInt()).also { input.readFully(it) }
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            return code to payload
        }

        fun frame(code: Int, bytes: ByteArray, last: Boolean = true) {
            require(bytes.size <= Wire.MAX_BYTES + 1)
            output.writeByte(code or if (last) 128 else 0)
            when {
                bytes.size < 126 -> output.writeByte(bytes.size)
                bytes.size <= 65535 -> { output.writeByte(126); output.writeShort(bytes.size) }
                else -> { output.writeByte(127); output.writeLong(bytes.size.toLong()) }
            }
            output.write(bytes)
            output.flush()
        }

        fun raw(text: String) = frame(1, text.toByteArray(UTF_8))

        fun read(): Envelope {
            while (true) {
                val (code, payload) = receive()
                when (code) {
                    1 -> return Wire.decode(UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString())
                    8 -> {
                        receivedClose = true
                        frame(8, payload)
                        throw EOFException()
                    }
                    9 -> frame(10, payload)
                    10 -> Unit
                    else -> error("Unexpected WebSocket frame")
                }
            }
        }

        fun reply(request: Envelope, vararg data: Pair<String, String>) =
            raw(Wire.encode(Envelope(Command.REPLY, request.seq, request.op, fields(*data))))

        fun event(text: String) = raw(Wire.encode(Envelope(Command.EVENT, 0, Op.MESSAGE, fields("text" to text))))

        fun serve() {
            var authChecks = 0
            while (true) {
                val request = read()
                when (request.op) {
                    Op.QR_START -> reply(request, "attempt" to "synthetic-attempt", "display" to "MICA-TEST-QR")
                    Op.QR_STATUS -> reply(request, "status" to if (++authChecks == 1) "waiting" else "authorized")
                    Op.CHATS -> reply(request, "chat" to "synthetic-chat")
                    Op.HISTORY -> reply(request, "text" to "synthetic history")
                    Op.SEND -> { reply(request, "status" to "accepted"); event("synthetic reply") }
                    Op.RESUME, Op.END -> reply(request)
                    else -> error("Unexpected synthetic operation")
                }
            }
        }
    }
}

fun main(args: Array<String>) {
    Fixture(Path.of(args.single())).use {
        println("Loopback port: ${it.port}. Press Enter to stop.")
        readlnOrNull()
    }
}
