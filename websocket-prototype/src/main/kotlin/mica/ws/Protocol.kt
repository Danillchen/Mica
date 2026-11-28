package mica.ws

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.io.Writer
import java.nio.CharBuffer
import java.nio.charset.StandardCharsets.UTF_8

enum class Failure { TLS, TRANSPORT, TIMEOUT, JSON, SIZE, CAPACITY, STOPPED, REMOTE }
class WireFailure(val category: Failure) : RuntimeException(category.name)

enum class Command(val wire: Int) { REQUEST(0), REPLY(1), EVENT(2), ERROR(3) }
enum class Op(val wire: Int) {
    OPEN(900), QR_START(901), QR_STATUS(902), CHATS(903), HISTORY(904),
    SEND(905), MESSAGE(906), RESUME(907), END(908)
}

data class Envelope(val cmd: Command, val seq: Int, val op: Op, val payload: JsonObject = JsonObject())

object Wire {
    const val MAX_BYTES = 64 * 1024
    const val MAX_DEPTH = 12
    const val MAX_STRING = 4096
    const val MAX_ELEMENTS = 128
    private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

    fun encode(frame: Envelope): String {
        val obj = JsonObject().apply {
            addProperty("ver", 1)
            addProperty("cmd", frame.cmd.wire)
            addProperty("seq", frame.seq)
            addProperty("opcode", frame.op.wire)
            add("payload", frame.payload)
        }
        validateTree(obj, 0)
        val output = StringBuilder()
        gson.toJson(obj, object : Writer() {
            override fun write(chars: CharArray, offset: Int, length: Int) {
                if (length > MAX_BYTES - output.length) throw WireFailure(Failure.SIZE)
                output.append(chars, offset, length)
            }
            override fun flush() = Unit
            override fun close() = Unit
        })
        return output.toString().also { decode(it) }
    }

    private fun validateTree(value: JsonElement, depth: Int) {
        if (depth > MAX_DEPTH) throw WireFailure(Failure.SIZE)
        when (value) {
            is JsonObject -> {
                if (value.size() > MAX_ELEMENTS) throw WireFailure(Failure.SIZE)
                value.entrySet().forEach { (key, item) ->
                    bounded(key)
                    validateTree(item, depth + 1)
                }
            }
            is JsonArray -> {
                if (value.size() > MAX_ELEMENTS) throw WireFailure(Failure.SIZE)
                value.forEach { validateTree(it, depth + 1) }
            }
            is JsonPrimitive -> if (value.isString) { bounded(value.asString) }
        }
    }

    fun byteCount(text: CharSequence): Int {
        if (text.length > MAX_BYTES) throw WireFailure(Failure.SIZE)
        val size = try { UTF_8.newEncoder().encode(CharBuffer.wrap(text)).remaining() }
        catch (_: java.nio.charset.CharacterCodingException) { throw WireFailure(Failure.JSON) }
        if (size > MAX_BYTES) throw WireFailure(Failure.SIZE)
        return size
    }

    fun decode(text: String): Envelope {
        byteCount(text)
        try {
            JsonReader(StringReader(text)).use { reader ->
                reader.strictness = Strictness.STRICT
                val root = value(reader, 0).asJsonObject
                if (reader.peek() != JsonToken.END_DOCUMENT ||
                    root.keySet() != setOf("ver", "cmd", "seq", "opcode", "payload") ||
                    number(root, "ver") != 1) invalid()
                val cmd = Command.entries.firstOrNull { it.wire == number(root, "cmd") } ?: invalid()
                val op = Op.entries.firstOrNull { it.wire == number(root, "opcode") } ?: invalid()
                val seq = number(root, "seq")
                if (cmd == Command.EVENT && seq != 0 || cmd != Command.EVENT && seq <= 0) invalid()
                return Envelope(cmd, seq, op, root.getAsJsonObject("payload") ?: invalid())
            }
        } catch (error: WireFailure) {
            throw error
        } catch (_: Exception) {
            invalid()
        }
    }

    private fun number(obj: JsonObject, name: String): Int {
        val field = obj.getAsJsonPrimitive(name) ?: invalid()
        if (!field.isNumber) invalid()
        return field.asString.toIntOrNull() ?: invalid()
    }

    private fun bounded(text: String): String {
        if (text.length > MAX_STRING) throw WireFailure(Failure.SIZE)
        // Reject escaped lone surrogates too, after JSON unescaping.
        byteCount(text)
        return text
    }

    private fun value(reader: JsonReader, depth: Int): JsonElement {
        if (depth > MAX_DEPTH) throw WireFailure(Failure.SIZE)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    if (size() >= MAX_ELEMENTS) throw WireFailure(Failure.SIZE)
                    val name = bounded(reader.nextName())
                    if (has(name)) invalid()
                    add(name, value(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                reader.beginArray()
                while (reader.hasNext()) {
                    if (size() >= MAX_ELEMENTS) throw WireFailure(Failure.SIZE)
                    add(value(reader, depth + 1))
                }
                reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(bounded(reader.nextString()))
            JsonToken.NUMBER -> {
                val literal = reader.nextString()
                if (literal.length > 64) throw WireFailure(Failure.SIZE)
                val number = literal.toBigDecimal()
                if (number.scale() !in -308..308) invalid()
                JsonPrimitive(number)
            }
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
            else -> invalid()
        }
    }

    private fun invalid(): Nothing = throw WireFailure(Failure.JSON)
}

fun fields(vararg values: Pair<String, String>) = JsonObject().apply {
    values.forEach { (name, value) -> addProperty(name, value) }
}
