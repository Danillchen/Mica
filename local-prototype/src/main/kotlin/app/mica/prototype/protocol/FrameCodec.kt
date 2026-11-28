package app.mica.prototype.protocol

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets.UTF_8

class ProtocolFailure : IOException("Invalid prototype frame")

enum class Kind(val wire: Int) { REQUEST(1), REPLY(2), EVENT(3), ERROR(4) }

enum class Operation(val wire: Int) {
    OPEN(1), CHATS(2), HISTORY(3), SEND(4), READ(5), CLOSE(6), MESSAGE(7)
}

data class Frame(val kind: Kind, val operation: Operation, val id: Int, val text: String = "")

object FrameCodec {
    const val MAX_FRAME = 64 * 1024
    const val HEADER = 16
    const val MAGIC = 0x4d494341

    fun read(input: DataInputStream): Frame {
        if (input.readInt() != MAGIC || input.readUnsignedByte() != 1) throw ProtocolFailure()
        val kindId = input.readUnsignedByte()
        val operationId = input.readUnsignedByte()
        if (input.readUnsignedByte() != 0) throw ProtocolFailure()
        val id = input.readInt()
        val length = input.readInt()
        val kind = Kind.entries.firstOrNull { it.wire == kindId } ?: throw ProtocolFailure()
        val operation = Operation.entries.firstOrNull { it.wire == operationId } ?: throw ProtocolFailure()
        if (length !in 0..MAX_FRAME - HEADER || !validId(kind, id)) throw ProtocolFailure()
        val payload = ByteArray(length)
        input.readFully(payload)
        val text = try {
            UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString()
        } catch (_: CharacterCodingException) {
            throw ProtocolFailure()
        }
        return Frame(kind, operation, id, text)
    }

    fun encode(text: String): ByteArray {
        if (text.length > MAX_FRAME - HEADER) throw ProtocolFailure()
        val buffer = try {
            UTF_8.newEncoder().encode(CharBuffer.wrap(text))
        } catch (_: CharacterCodingException) {
            throw ProtocolFailure()
        }
        if (buffer.remaining() > MAX_FRAME - HEADER) throw ProtocolFailure()
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    fun write(output: DataOutputStream, frame: Frame, bytes: ByteArray = encode(frame.text)) {
        if (bytes.size > MAX_FRAME - HEADER || !validId(frame.kind, frame.id)) throw ProtocolFailure()
        output.writeInt(MAGIC)
        output.writeByte(1)
        output.writeByte(frame.kind.wire)
        output.writeByte(frame.operation.wire)
        output.writeByte(0)
        output.writeInt(frame.id)
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }

    private fun validId(kind: Kind, id: Int) = if (kind == Kind.EVENT) id == 0 else id > 0
}
