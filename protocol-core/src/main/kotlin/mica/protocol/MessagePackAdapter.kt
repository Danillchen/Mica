package mica.protocol

import org.msgpack.core.MessagePack
import org.msgpack.core.MessagePacker
import org.msgpack.core.MessageSizeException
import org.msgpack.core.MessageInsufficientBufferException
import org.msgpack.core.MessagePackException
import org.msgpack.value.ValueType
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger

internal object MessagePackAdapter {
    private val lower = BigInteger.valueOf(Long.MIN_VALUE)
    private val upper = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)

    private class Container(val array: MutableList<Value>?, val map: MutableMap<String, Value>?, var left: Int, private val allowIntegerKeys: Boolean = false) {
        private var key: String? = null

        fun add(value: Value) {
            if (array != null) array.add(value)
            else {
                val name = key
                if (name == null) {
                    val parsed = when (value) {
                        is Value.Text -> value.value
                        is Value.Integer -> {
                            if (!allowIntegerKeys) reject(Problem.TYPE)
                            value.value.toString()
                        }
                        else -> {
                            println("MSGPACK.UNSUPPORTED_KEY_TYPE " + value.javaClass.simpleName)
                            reject(Problem.TYPE)
                        }
                    }
                    if (map!!.containsKey(parsed)) reject(Problem.DUPLICATE)
                    key = parsed
                } else {
                    map!![name] = value
                    key = null
                }
            }
            left--
        }
    }

    fun decode(bytes: ByteArray, offset: Int, length: Int,
        collectionLimit: Int = Limits.COLLECTION, valueLimit: Int = Limits.VALUES, allowIntegerKeys: Boolean = false): Value = translate {
        MessagePack.newDefaultUnpacker(bytes, offset, length).use { input ->
            val stack = ArrayDeque<Container>()
            var reserved = 1
            var root: Value = Value.Nil
            var first = true

            fun remaining(): Long = length.toLong() - input.totalReadBytes

            fun readBytes(size: Int, max: Int): ByteArray {
                if (size !in 0..max) reject(Problem.SIZE)
                if (size.toLong() > remaining()) reject(Problem.TRUNCATED)
                return ByteArray(size).also { input.readPayload(it) }
            }

            while (first || stack.isNotEmpty()) {
                val parent = stack.lastOrNull()
                var child: Container? = null
                if (remaining() <= 0) reject(Problem.TRUNCATED)
                val type = input.nextFormat.valueType
                val value = when (type) {
                    ValueType.NIL -> { input.unpackNil(); Value.Nil }
                    ValueType.BOOLEAN -> Value.Bool(input.unpackBoolean())
                    ValueType.INTEGER -> Value.Integer(input.unpackBigInteger())
                    ValueType.FLOAT -> Value.Decimal(input.unpackDouble().also {
                        if (!it.isFinite()) reject(Problem.TYPE)
                    })
                    ValueType.STRING -> Value.Text(strictString(readBytes(input.unpackRawStringHeader(), Limits.STRING)))
                    ValueType.BINARY -> Value.Binary(readBytes(input.unpackBinaryHeader(), Limits.BINARY))
                    ValueType.ARRAY, ValueType.MAP -> {
                        if (stack.size >= Limits.DEPTH) reject(Problem.DEPTH)
                        val map = type == ValueType.MAP
                        val count = if (map) input.unpackMapHeader() else input.unpackArrayHeader()
                        if (count !in 0..collectionLimit) reject(Problem.SIZE)
                        val slots = if (map) count * 2 else count
                        if (slots > valueLimit - reserved) reject(Problem.SIZE)
                        if (slots.toLong() > remaining()) reject(Problem.TRUNCATED)
                        reserved += slots
                        if (map) {
                            val fields = LinkedHashMap<String, Value>()
                            child = Container(null, fields, slots, allowIntegerKeys)
                            Value.Object(fields)
                        } else {
                            val values = ArrayList<Value>(count)
                            child = Container(values, null, slots)
                            Value.Array(values)
                        }
                    }
                    ValueType.EXTENSION -> reject(Problem.TYPE)
                }
                if (first) { root = value; first = false } else parent!!.add(value)
                if (child != null && child.left != 0) stack.addLast(child)
                while (stack.lastOrNull()?.left == 0) stack.removeLast()
            }
            if (remaining() != 0L) reject(Problem.TRAILING)
            root
        }
    }

    fun encode(value: Value): ByteArray = translate {
        val bytes = ByteArrayOutputStream()
        val bounded = object : OutputStream() {
            override fun write(b: Int) {
                if (bytes.size() >= Limits.PAYLOAD) reject(Problem.SIZE)
                bytes.write(b)
            }
            override fun write(b: ByteArray, offset: Int, length: Int) {
                if (length > Limits.PAYLOAD - bytes.size()) reject(Problem.SIZE)
                bytes.write(b, offset, length)
            }
        }
        MessagePack.newDefaultPacker(bounded).use { output ->
            var count = 0
            fun write(item: Value, depth: Int) {
                if (++count > Limits.VALUES) reject(Problem.SIZE)
                when (item) {
                    Value.Nil -> output.packNil()
                    is Value.Bool -> output.packBoolean(item.value)
                    is Value.Integer -> {
                        if (item.value < lower || item.value > upper) reject(Problem.TYPE)
                        output.packBigInteger(item.value)
                    }
                    is Value.Decimal -> {
                        if (!item.value.isFinite()) reject(Problem.TYPE)
                        output.packDouble(item.value)
                    }
                    is Value.Text -> output.writeText(item.value)
                    is Value.Binary -> {
                        val raw = item.bytes()
                        output.packBinaryHeader(raw.size).writePayload(raw)
                    }
                    is Value.Array -> {
                        checkContainer(depth, item.values.size)
                        output.packArrayHeader(item.values.size)
                        item.values.forEach { write(it, depth + 1) }
                    }
                    is Value.Object -> {
                        checkContainer(depth, item.fields.size)
                        output.packMapHeader(item.fields.size)
                        item.fields.forEach { (key, child) ->
                            write(Value.Text(key), depth + 1)
                            write(child, depth + 1)
                        }
                    }
                }
            }
            write(value, 0)
        }
        bytes.toByteArray()
    }

    private fun checkContainer(depth: Int, size: Int) {
        if (depth >= Limits.DEPTH) reject(Problem.DEPTH)
        if (size > Limits.COLLECTION) reject(Problem.SIZE)
    }

    private fun MessagePacker.writeText(text: String) {
        val raw = utf8(text, Limits.STRING)
        packRawStringHeader(raw.size).writePayload(raw)
    }

    private inline fun <T> translate(action: () -> T): T = try { action() }
    catch (_: MessageInsufficientBufferException) { reject(Problem.TRUNCATED) }
    catch (_: MessageSizeException) { reject(Problem.SIZE) }
    catch (_: MessagePackException) { reject(Problem.MALFORMED) }
    catch (_: IOException) { reject(Problem.MALFORMED) }
}
