package mica.network

import mica.protocol.*
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

internal object LoopbackNative {
    external fun connect(id: Long, port: Int, cert: ByteArray): Int
}

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("lifecycle"))) {
        repeat(1000) {
            val handle = KolibriNative.create()
            check(handle > 0 && KolibriNative.create() == 0L)
            KolibriNative.close(handle)
            KolibriNative.close(handle)
            check(KolibriNative.send(handle, ByteArray(10)) == 0)
            check(KolibriNative.receive(handle) == null)
        }
        println("PASS 1000 native session lifecycles, duplicate close and stale handles")
        return
    }
    val directory = Path.of(args[0])
    val native = args[1] == "kolibri"
    val frame = PacketCodec.encode(Packet(10, 0, 1, 41, Value.Nil))
    val certificate = Files.readAllBytes(directory.resolve("server.cer"))
    val trust = loopbackTrust(directory.resolve("trust.p12"))
    repeat(3) {
        peer(directory, script = { socket ->
            socket.tcpNoDelay = true
            val input = DataInputStream(socket.inputStream)
            val data = ByteArray(frame.size)
            repeat(1100) {
                input.readFully(data)
                check(data.contentEquals(frame))
                socket.outputStream.write(data)
            }
            // Cancellation of an idle receive releases the underlying socket.
            check(runCatching { input.read() }.getOrDefault(-1) == -1)
        }, client = { port ->
            val wire: WireTransport = if (native) {
                val id = KolibriNative.create()
                check(id != 0L && KolibriNative.create() == 0L)
                KolibriTransport(id) { handle -> LoopbackNative.connect(handle, port, certificate) }
            } else MobileTls(MobileTarget.local(port, trust))
            wire.use {
                val replies = ArrayBlockingQueue<ByteArray>(1)
                it.connect(object : TransportListener {
                    override fun binary(bytes: ByteArray) { check(replies.offer(bytes)) }
                    override fun text(value: String) = error("unexpected text")
                    override fun failed(problem: NetworkProblem) {}
                })
                fun exchange() {
                    it.send(frame).get(2, TimeUnit.SECONDS)
                    check(frame.contentEquals(replies.poll(2, TimeUnit.SECONDS)))
                }
                repeat(100) { exchange() }
                val start = System.nanoTime()
                repeat(1000) { exchange() }
                println("backend=${args[1]} replies=1000 elapsedNs=${System.nanoTime()-start}")
            }
        })
    }
}

