package mica.protocol

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets.UTF_8

object Limits {
    const val PACKET = 64 * 1024
    const val HEADER = 10
    const val PAYLOAD = PACKET - HEADER
    const val NORMALIZED_PAYLOAD = 32 * 1024 * 1024
    const val NORMALIZED_PACKET = NORMALIZED_PAYLOAD + HEADER
    const val NORMALIZED_COLLECTION = 16384
    const val NORMALIZED_VALUES = 262144
    const val DEPTH = 16
    const val COLLECTION = 256
    const val VALUES = 4096
    const val STRING = 16 * 1024
    const val BINARY = 32 * 1024
    const val PENDING = 16
    const val EVENTS = 64
}

enum class Problem { SIZE, DEPTH, TYPE, TRUNCATED, TRAILING, DUPLICATE, UTF8, COMPRESSION, MALFORMED }
class PacketException(val problem: Problem) : IllegalArgumentException(problem.name)
internal fun reject(problem: Problem): Nothing = throw PacketException(problem)

sealed interface Value {
    data object Nil : Value
    data class Bool(val value: Boolean) : Value
    data class Integer(val value: BigInteger) : Value
    data class Decimal(val value: Double) : Value
    data class Text(val value: String) : Value
    class Binary(bytes: ByteArray) : Value {
        init { if (bytes.size > Limits.BINARY) reject(Problem.SIZE) }
        private val content = bytes.copyOf()
        fun bytes(): ByteArray = content.copyOf()
        override fun equals(other: Any?) = other is Binary && content.contentEquals(other.content)
        override fun hashCode() = content.contentHashCode()
    }
    data class Array(val values: List<Value>) : Value
    data class Object(val fields: Map<String, Value>) : Value
}

data class Packet(val version: Int, val command: Int, val sequence: Int, val opcode: Int, val body: Value) {
    init {
        if (version !in 0..255 || command !in 0..255 || sequence !in 0..65535 || opcode !in 0..65535) {
            reject(Problem.TYPE)
        }
    }
}

internal fun utf8(text: String, limit: Int): ByteArray {
    if (text.length > limit) reject(Problem.SIZE)
    val bytes = try { UTF_8.newEncoder().encode(CharBuffer.wrap(text)) }
    catch (_: CharacterCodingException) { reject(Problem.UTF8) }
    if (bytes.remaining() > limit) reject(Problem.SIZE)
    return ByteArray(bytes.remaining()).also { bytes.get(it) }
}

internal fun strictString(bytes: ByteArray): String =
    try { UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
    catch (_: CharacterCodingException) { reject(Problem.UTF8) }

object PacketCodec {
    /** Validate the stream header before allocating or reading the stated payload. */
    fun payloadLength(header: ByteArray): Int {
        if (header.size < Limits.HEADER) reject(Problem.TRUNCATED)
        if (header.size > Limits.PACKET) reject(Problem.SIZE)
        val packed = ByteBuffer.wrap(header).getInt(6)
        if (packed ushr 24 != 0) reject(Problem.COMPRESSION)
        val length = packed and 0xffffff
        if (length > Limits.PAYLOAD) reject(Problem.SIZE)
        return length
    }

    fun encode(packet: Packet): ByteArray {
        val payload = MessagePackAdapter.encode(packet.body)
        return ByteBuffer.allocate(Limits.HEADER + payload.size)
            .put(packet.version.toByte()).put(packet.command.toByte())
            .putShort(packet.sequence.toShort()).putShort(packet.opcode.toShort())
            .putInt(payload.size).put(payload).array()
    }

    fun decode(bytes: ByteArray): Packet = decodeFrame(bytes, false)

    /** Only for frames already validated and decompressed by the native transport. */
    fun decodeNormalized(bytes: ByteArray): Packet = decodeFrame(bytes, true)

    private fun decodeFrame(bytes: ByteArray, normalized: Boolean): Packet {
        val max = if (normalized) Limits.NORMALIZED_PACKET else Limits.PACKET
        if (bytes.size > max) reject(Problem.SIZE)
        if (bytes.size < Limits.HEADER) reject(Problem.TRUNCATED)
        val header = ByteBuffer.wrap(bytes)
        val version = header.get().toInt() and 255
        val command = header.get().toInt() and 255
        val sequence = header.short.toInt() and 65535
        val opcode = header.short.toInt() and 65535
        val length = if (normalized) {
            header.getInt(6).also {
                if (it !in 0..Limits.NORMALIZED_PAYLOAD) reject(Problem.SIZE)
            }
        } else payloadLength(bytes)
        header.position(Limits.HEADER)
        if (length > header.remaining()) reject(Problem.TRUNCATED)
        if (length < header.remaining()) reject(Problem.TRAILING)
        val body = if (length == 0) Value.Nil else if (normalized) {
            MessagePackAdapter.decode(bytes, Limits.HEADER, length,
                Limits.NORMALIZED_COLLECTION, Limits.NORMALIZED_VALUES, allowIntegerKeys = true)
        } else MessagePackAdapter.decode(bytes, Limits.HEADER, length)
        return Packet(version, command, sequence, opcode, body)
    }

    fun decodeText(text: String): Packet = JsonPacketReader.decode(text)
}
