package mica.protocol

import java.lang.management.ManagementFactory
import java.math.BigInteger
import java.nio.ByteBuffer
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import kotlin.random.Random

private fun hex(text: String) = HexFormat.of().parseHex(text.replace(" ", ""))
private fun payload(bytes: ByteArray, flag: Int = 0, length: Int = bytes.size): ByteArray =
    ByteBuffer.allocate(10 + bytes.size).put(10).put(1).putShort(2).putShort(3)
        .putInt((flag shl 24) or length).put(bytes).array()

private fun number(value: Long) = Value.Integer(BigInteger.valueOf(value))
private fun failWith(problem: Problem, action: () -> Any?) {
    val error = runCatching(action).exceptionOrNull() as? PacketException
    check(error?.problem == problem) { "Expected $problem, got ${error?.problem}" }
}

fun main() {
    var passed = 0
    fun test(name: String, action: () -> Unit) {
        action()
        passed++
        println("PASS $name")
    }

    test("golden interoperable binary header and MessagePack payload") {
        val bytes = hex("0a 01 ffff abcd 00000005 81 a2 6964 07")
        val expected = Packet(10, 1, 65535, 43981, Value.Object(mapOf("id" to number(7))))
        check(PacketCodec.decode(bytes) == expected)
        check(PacketCodec.encode(expected).contentEquals(bytes))
    }

    test("binary round trip, unsigned 64-bit and typed values") {
        val body = Value.Array(listOf(Value.Nil, Value.Bool(true), Value.Decimal(4.25),
            Value.Integer(BigInteger("18446744073709551615")), number(Long.MIN_VALUE),
            Value.Text("Мика 😀"), Value.Binary(byteArrayOf(1, 2))))
        val packet = Packet(255, 255, 0, 65535, body)
        check(PacketCodec.decode(PacketCodec.encode(packet)) == packet)
        check(PacketCodec.decode(payload(byteArrayOf())).body == Value.Nil)
        failWith(Problem.TYPE) { Packet(256, 0, 0, 0, body) }
    }

    test("frame bounds, declared length and early compression refusal") {
        failWith(Problem.SIZE) { PacketCodec.decode(ByteArray(Limits.PACKET + 1)) }
        failWith(Problem.TRUNCATED) { PacketCodec.decode(ByteArray(9)) }
        failWith(Problem.TRUNCATED) { PacketCodec.decode(payload(byteArrayOf(0), length = 2)) }
        failWith(Problem.TRAILING) { PacketCodec.decode(payload(byteArrayOf(0), length = 0)) }
        failWith(Problem.SIZE) { PacketCodec.decode(payload(byteArrayOf(), length = 0xffffff)) }
        failWith(Problem.COMPRESSION) { PacketCodec.decode(payload(byteArrayOf(), flag = 1)) }
        failWith(Problem.COMPRESSION) { PacketCodec.decode(payload(byteArrayOf(), flag = 255)) }
        val exact = ByteBuffer.allocate(Limits.PAYLOAD).put(0x92.toByte()).put(0xc5.toByte())
            .putShort(Limits.BINARY.toShort()).put(ByteArray(Limits.BINARY)).put(0xc5.toByte())
        val remainder = exact.remaining() - 2
        exact.putShort(remainder.toShort()).put(ByteArray(remainder))
        check(PacketCodec.decode(payload(exact.array())).body is Value.Array)
    }

    test("native normalized payload larger than 24-bit wire length") {
        val count = 1025
        val raw = ByteBuffer.allocate(3 + count * (3 + Limits.STRING))
        raw.put(0xdc.toByte()).putShort(count.toShort())
        repeat(count) {
            raw.put(0xda.toByte()).putShort(Limits.STRING.toShort())
            raw.position(raw.position() + Limits.STRING)
        }
        val frame = payload(raw.array())
        check(raw.capacity() > 0xffffff)
        check((PacketCodec.decodeNormalized(frame).body as Value.Array).values.size == count)
        failWith(Problem.SIZE) { PacketCodec.decode(frame) }
        failWith(Problem.SIZE) {
            PacketCodec.decodeNormalized(payload(byteArrayOf(), length = Limits.NORMALIZED_PAYLOAD + 1))
        }
    }

    test("binary field and UTF-8 byte boundaries") {
        val data = Value.Binary(ByteArray(Limits.BINARY))
        val text = Value.Text("я".repeat(Limits.STRING / 2))
        for (item in listOf(data, text)) {
            val packet = Packet(10, 0, 0, 0, item)
            check(PacketCodec.decode(PacketCodec.encode(packet)) == packet)
        }
        failWith(Problem.SIZE) { PacketCodec.decode(payload(hex("c5 8001"))) }
        failWith(Problem.SIZE) { PacketCodec.decode(payload(hex("da 4001"))) }
        failWith(Problem.TRUNCATED) { PacketCodec.decode(payload(hex("c4 10 00"))) }
        failWith(Problem.UTF8) { PacketCodec.decode(payload(hex("a2 c3 28"))) }
    }

    test("CVE-2026-90472 guard: local depth boundary on known and unknown fields") {
        val allowed = ByteArray(Limits.DEPTH + 1) { if (it < Limits.DEPTH) 0x91.toByte() else 0 }
        check(PacketCodec.decode(payload(allowed)).body is Value.Array)
        val overLocalLimit = byteArrayOf(0x91.toByte()) + allowed
        failWith(Problem.DEPTH) { PacketCodec.decode(payload(overLocalLimit)) }
        failWith(Problem.DEPTH) { PacketCodec.decode(payload(hex("81 a1 78") + allowed)) }
    }

    test("CVE-2026-90473 guard: reject over-limit map count before parsing pairs") {
        // Benign synthetic count just above Mica's bound, with no map entries.
        val count = Limits.COLLECTION + 1
        val map = ByteBuffer.allocate(5).put(0xdf.toByte()).putInt(count).array()
        failWith(Problem.SIZE) { PacketCodec.decode(payload(map)) }
        failWith(Problem.SIZE) { PacketCodec.decode(payload(hex("81 a1 78") + map)) }
    }

    test("collection boundary and cumulative value budget") {
        val accepted = hex("dc 0100") + ByteArray(256)
        check((PacketCodec.decode(payload(accepted)).body as Value.Array).values.size == 256)
        failWith(Problem.SIZE) { PacketCodec.decode(payload(hex("dc 0101"))) }
        val budget = hex("dc 0010") + List(16) { accepted }.fold(ByteArray(0), ByteArray::plus)
        failWith(Problem.SIZE) { PacketCodec.decode(payload(budget)) }
    }

    test("invalid values, duplicate keys, unsupported type and trailing payload") {
        failWith(Problem.DUPLICATE) { PacketCodec.decode(payload(hex("82 a1 78 00 a1 78 01"))) }
        failWith(Problem.TYPE) { PacketCodec.decode(payload(hex("81 01 02"))) }
        failWith(Problem.TYPE) { PacketCodec.decode(payload(hex("d4 01 01"))) }
        failWith(Problem.TRUNCATED) { PacketCodec.decode(payload(hex("92 00"))) }
        failWith(Problem.TRAILING) { PacketCodec.decode(payload(hex("00 01"))) }
    }

    test("JSON envelope, bounded unknown fields and strict types") {
        val prefix = """{"ver":10,"cmd":1,"seq":9,"opcode":7,"payload":null"""
        check(PacketCodec.decodeText(prefix + ""","future":{"items":[1,true]}}""").body == Value.Nil)
        failWith(Problem.DUPLICATE) { PacketCodec.decodeText(prefix + ""","seq":2}""") }
        failWith(Problem.TYPE) { PacketCodec.decodeText(prefix.replace("\"seq\":9", "\"seq\":\"9\"") + "}") }
        failWith(Problem.DEPTH) {
            PacketCodec.decodeText(prefix + ""","future":""" + "[".repeat(16) + "0" + "]".repeat(16) + "}")
        }
        failWith(Problem.MALFORMED) { PacketCodec.decodeText(prefix + ""","future":[1,]}""") }
        failWith(Problem.SIZE) { PacketCodec.decodeText(" ".repeat(Limits.PACKET + 1)) }
    }

    test("reply correlation, collisions across wrap, late responses, and FIFO events") {
        val entries = mutableListOf<LogEntry>()
        Exchange(65535, ProtocolLog { entries.add(it) }).use { exchange ->
            val a = exchange.begin(10, 0, 30, Value.Text("synthetic-log-marker"), 5000)
            val b = exchange.begin(10, 0, 31, Value.Nil, 5000)
            check(a.packet.sequence == 65535 && b.packet.sequence == 0)
            check(exchange.reply(b.packet.copy(opcode = 30)) == ExchangeResult.WRONG_OPCODE)
            check(exchange.reply(b.packet.copy(command = 1)) == ExchangeResult.MATCHED)
            check(b.response.get().opcode == 31 && !a.response.isDone)
            check(exchange.reply(b.packet) == ExchangeResult.LATE_OR_UNKNOWN)
            repeat(Limits.EVENTS) { check(exchange.event(a.packet.copy(sequence = it)) == ExchangeResult.EVENT) }
            check(exchange.event(a.packet) == ExchangeResult.CAPACITY)
            repeat(Limits.EVENTS) { check(exchange.pollEvent()?.sequence == it) }
            check(entries.none { "synthetic-log-marker" in it.toString() })
        }
    }

    test("bounded pending, explicit cancellation, timeout and shutdown") {
        Exchange().use { exchange ->
            val all = List(Limits.PENDING) { exchange.begin(10, 0, 30, Value.Nil, 5000) }
            val overflow = runCatching { exchange.begin(10, 0, 30, Value.Nil, 5000) }.exceptionOrNull()
            check((overflow as? ExchangeException)?.result == ExchangeResult.CAPACITY)
            check(all[0].response.cancel(false))
            check(exchange.reply(all[0].packet) == ExchangeResult.LATE_OR_UNKNOWN)
            val timed = exchange.begin(10, 0, 30, Value.Nil, 25)
            val exception = runCatching { timed.response.get(2, TimeUnit.SECONDS) }.exceptionOrNull()?.cause
            check((exception as? ExchangeException)?.result == ExchangeResult.TIMEOUT)
            check(exchange.reply(timed.packet) == ExchangeResult.LATE_OR_UNKNOWN)
            exchange.close()
            check(all.drop(1).all { it.response.isCompletedExceptionally })
            check(exchange.event(timed.packet) == ExchangeResult.STOPPED)
        }
        check(Thread.getAllStackTraces().keys.none { it.isAlive && it.name == "mica-protocol-deadline" })
    }

    test("exhausted connection sequence space does not reuse historical IDs") {
        Exchange().use { exchange ->
            repeat(65536) { value ->
                val ticket = exchange.begin(10, 0, 30, Value.Nil, 5000)
                check(ticket.packet.sequence == value)
                check(ticket.response.cancel(false))
            }
            val error = runCatching { exchange.begin(10, 0, 30, Value.Nil, 5000) }.exceptionOrNull()
            check((error as? ExchangeException)?.result == ExchangeResult.NEW_CONNECTION)
        }
    }

    test("seeded malformed inputs and allocation measurement") {
        val random = Random(20261128)
        val runtime = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        if (runtime?.isThreadAllocatedMemorySupported == true && !runtime.isThreadAllocatedMemoryEnabled) {
            runtime.isThreadAllocatedMemoryEnabled = true
        }
        val id = Thread.currentThread().id
        val before = runtime?.getThreadAllocatedBytes(id) ?: -1
        val start = System.nanoTime()
        val deadline = start + TimeUnit.SECONDS.toNanos(5)
        var accepted = 0
        var rejected = 0
        repeat(4000) { iteration ->
            check(System.nanoTime() < deadline) { "Fuzz duration exceeded" }
            val bytes = random.nextBytes(random.nextInt(1, 129))
            try {
                PacketCodec.decode(if (iteration % 2 == 0) payload(bytes) else bytes)
                accepted++
            } catch (_: PacketException) {
                rejected++
            }
        }
        check(rejected > 0 && rejected + accepted == 4000)
        val after = runtime?.getThreadAllocatedBytes(id) ?: -1
        println("FUZZ seed=20261128 iterations=4000 accepted=$accepted rejected=$rejected elapsed_ms=${(System.nanoTime() - start) / 1_000_000} thread_allocated_bytes=${if (before >= 0 && after >= 0) after - before else -1}")
    }
    println("TOTAL passed=$passed")
}
