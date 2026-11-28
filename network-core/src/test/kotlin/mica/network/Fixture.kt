package mica.network

import mica.protocol.Packet
import mica.protocol.PacketCodec
import mica.protocol.Limits
import mica.protocol.Value
import java.io.*
import java.net.InetAddress
import java.net.SocketException
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.*

/** Minimal loopback-only test peer. The client uses the JDK WebSocket implementation. */
internal class Fixture(
    directory: Path,
    certificate: String = "server",
    private val run: (Peer) -> Unit = { it.serveQr() }
) : Closeable {
    private val tls = SSLContext.getInstance("TLS").apply {
        val keyStore = KeyStore.getInstance("PKCS12")
        val password = "changeit".toCharArray()
        Files.newInputStream(directory.resolve("$certificate.p12")).use { keyStore.load(it, password) }
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore, password)
        init(factory.keyManagers, null, null)
    }
    private val server = tls.serverSocketFactory.createServerSocket(
        0, 8, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    )
    val port: Int = server.localPort
    val connections = AtomicInteger()
    val disconnected = AtomicInteger()
    @Volatile private var active: SSLSocket? = null
    @Volatile private var unexpected: Throwable? = null
    private val worker = Thread(::serve, "mica-net-fixture").apply { start() }

    private fun serve() {
        try {
            while (!server.isClosed) {
                val socket = server.accept() as SSLSocket
                active = socket
                connections.incrementAndGet()
                try {
                    socket.use {
                        if (server.isClosed) return
                        socket.soTimeout = 5000
                        socket.startHandshake()
                        val peer = Peer(socket)
                        peer.upgrade()
                        val open = peer.request()
                        check(open.opcode == LocalContract.OPEN)
                        peer.reply(open, LocalContract.fields("status" to Value.Text("ready")))
                        run(peer)
                    }
                } catch (_: IOException) {
                    // The negative cases intentionally reject TLS or abort sockets.
                } finally {
                    active = null
                    disconnected.incrementAndGet()
                }
            }
        } catch (error: Throwable) {
            if (!server.isClosed || error !is SocketException && error !is InterruptedException) unexpected = error
        }
    }

    override fun close() {
        server.close()
        active?.close()
        worker.interrupt()
        worker.join(3000)
        check(!worker.isAlive)
        unexpected?.let { throw AssertionError("Unexpected fixture failure", it) }
    }

    class Peer(socket: SSLSocket) {
        private val input = DataInputStream(BufferedInputStream(socket.inputStream))
        private val output = DataOutputStream(BufferedOutputStream(socket.outputStream))

        fun upgrade() {
            val header = ByteArrayOutputStream()
            var end = 0
            while (end != 0x0d0a0d0a) {
                check(header.size() < 8192)
                val next = input.readUnsignedByte()
                header.write(next)
                end = (end shl 8) or next
            }
            val lines = header.toString(Charsets.US_ASCII).split("\r\n")
            check(lines.first() == "GET /mica-network-test HTTP/1.1")
            val key = lines.first { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }.substringAfter(':').trim()
            check(Base64.getDecoder().decode(key).size == 16)
            val digest = MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
            val accept = Base64.getEncoder().encodeToString(digest)
            output.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII))
            output.flush()
        }

        fun frame(op: Int, bytes: ByteArray, final: Boolean = true) {
            require(bytes.size <= Limits.PACKET + 1)
            output.writeByte(op or if (final) 128 else 0)
            when {
                bytes.size < 126 -> output.writeByte(bytes.size)
                bytes.size <= 65535 -> { output.writeByte(126); output.writeShort(bytes.size) }
                else -> { output.writeByte(127); output.writeLong(bytes.size.toLong()) }
            }
            output.write(bytes)
            output.flush()
        }

        fun request(): Packet {
            while (true) {
                val op = input.readUnsignedByte()
                check(op and 0xf0 == 0x80)
                val encoded = input.readUnsignedByte()
                check(encoded and 0x80 != 0)
                val size = when (val length = encoded and 127) {
                    126 -> input.readUnsignedShort().toLong()
                    127 -> input.readLong()
                    else -> length.toLong()
                }
                check(size in 0..Limits.PACKET.toLong())
                val mask = ByteArray(4).also { input.readFully(it) }
                val data = ByteArray(size.toInt()).also { input.readFully(it) }
                for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
                when (op and 15) {
                    2 -> return PacketCodec.decode(data).also { check(it.command == LocalContract.REQUEST) }
                    8 -> { frame(8, data); throw EOFException() }
                    9 -> frame(10, data)
                    10 -> Unit
                    else -> error("Unexpected fixture frame")
                }
            }
        }

        fun reply(request: Packet, body: Value = Value.Nil) =
            frame(2, PacketCodec.encode(request.copy(command = LocalContract.REPLY, body = body)))

        fun serveQr(status: String = "authorized", ttlMs: Long = 3000, pollMs: Long = 10,
                    operations: MutableList<Int>? = null) {
            var polls = 0
            while (true) {
                val packet = request()
                operations?.add(packet.opcode)
                when (packet.opcode) {
                    LocalContract.QR_BEGIN -> issue(packet, ttlMs, pollMs)
                    LocalContract.QR_POLL -> {
                        check(packet.body == LocalContract.fields("attempt" to Value.Text("synthetic-attempt-marker")))
                        val phase = when {
                            status in setOf("denied", "expired", "waiting") -> status
                            ++polls == 1 -> "waiting"
                            else -> "confirmed"
                        }
                        reply(packet, LocalContract.fields("status" to Value.Text(phase)))
                    }
                    LocalContract.QR_COMPLETE -> reply(packet, LocalContract.fields(
                        "status" to Value.Text(status), "token" to Value.Text("synthetic-token-marker")
                    ))
                    LocalContract.END -> reply(packet)
                    else -> error("Unexpected synthetic operation")
                }
            }
        }

        fun issue(packet: Packet, ttlMs: Long = 3000, pollMs: Long = 10) {
            reply(packet, LocalContract.fields(
                "attempt" to Value.Text("synthetic-attempt-marker"),
                "display" to Value.Text("synthetic-display-marker"),
                "ttlMs" to Value.Integer(ttlMs.toBigInteger()),
                "pollMs" to Value.Integer(pollMs.toBigInteger())
            ))
        }
    }
}

fun main(args: Array<String>) {
    val directory = Path.of(args.single())
    Fixture(directory).use { server ->
        val javaBin = Path.of(System.getProperty("java.home"), "bin", "java.exe")
        val child = ProcessBuilder(javaBin.toString(), "-cp", System.getProperty("java.class.path"),
            "mica.network.MainKt", "--local", server.port.toString(), directory.resolve("trust.p12").toString())
            .inheritIO().start()
        try {
            check(child.waitFor(12, java.util.concurrent.TimeUnit.SECONDS) && child.exitValue() == 0)
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }
}
