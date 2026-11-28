package mica.protocol

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.math.BigInteger

internal object JsonPacketReader {
    fun decode(text: String): Packet {
        utf8(text, Limits.PACKET)
        try {
            JsonReader(StringReader(text)).use { input ->
                input.strictness = Strictness.STRICT
                val root = Reader(input).read() as? Value.Object ?: reject(Problem.TYPE)
                if (input.peek() != JsonToken.END_DOCUMENT) reject(Problem.TRAILING)
                fun number(name: String): Int {
                    val n = (root.fields[name] as? Value.Integer)?.value ?: reject(Problem.TYPE)
                    if (n.signum() < 0 || n.bitLength() > 16) reject(Problem.TYPE)
                    return n.toInt()
                }
                return Packet(number("ver"), number("cmd"), number("seq"), number("opcode"),
                    root.fields["payload"] ?: reject(Problem.TYPE))
            }
        } catch (error: PacketException) {
            throw error
        } catch (_: Exception) {
            reject(Problem.MALFORMED)
        }
    }

    private class Reader(private val input: JsonReader) {
        private var values = 0

        private fun count() {
            if (++values > Limits.VALUES) reject(Problem.SIZE)
        }

        fun read(depth: Int = 0): Value {
            count()
            return when (input.peek()) {
                JsonToken.BEGIN_ARRAY -> {
                    if (depth >= Limits.DEPTH) reject(Problem.DEPTH)
                    input.beginArray()
                    val items = ArrayList<Value>()
                    while (input.hasNext()) {
                        if (items.size >= Limits.COLLECTION) reject(Problem.SIZE)
                        items.add(read(depth + 1))
                    }
                    input.endArray()
                    Value.Array(items)
                }
                JsonToken.BEGIN_OBJECT -> {
                    if (depth >= Limits.DEPTH) reject(Problem.DEPTH)
                    input.beginObject()
                    val fields = LinkedHashMap<String, Value>()
                    while (input.hasNext()) {
                        if (fields.size >= Limits.COLLECTION) reject(Problem.SIZE)
                        count()
                        val key = checked(input.nextName())
                        if (fields.containsKey(key)) reject(Problem.DUPLICATE)
                        fields[key] = read(depth + 1)
                    }
                    input.endObject()
                    Value.Object(fields)
                }
                JsonToken.STRING -> Value.Text(checked(input.nextString()))
                JsonToken.BOOLEAN -> Value.Bool(input.nextBoolean())
                JsonToken.NULL -> { input.nextNull(); Value.Nil }
                JsonToken.NUMBER -> {
                    val literal = input.nextString()
                    if (literal.length > 64) reject(Problem.SIZE)
                    if (literal.any { it == '.' || it == 'e' || it == 'E' }) {
                        Value.Decimal(literal.toDouble().also { if (!it.isFinite()) reject(Problem.TYPE) })
                    } else {
                        val integer = BigInteger(literal)
                        if (integer.bitLength() > (if (integer.signum() < 0) 63 else 64)) reject(Problem.TYPE)
                        Value.Integer(integer)
                    }
                }
                else -> reject(Problem.TYPE)
            }
        }

        private fun checked(text: String): String = text.also { utf8(it, Limits.STRING) }
    }
}
