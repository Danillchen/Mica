package mica.network

import mica.protocol.Packet
import mica.protocol.Value
import java.math.BigInteger
import java.util.concurrent.TimeUnit

internal object ChatRead {
    internal const val OPCODE = 50
    private fun Value?.integer() = (this as? Value.Integer)?.value
    private fun Value?.fields() = (this as? Value.Object)?.fields.orEmpty()
    internal data class Mark(val unread: BigInteger, val mark: BigInteger)
    internal fun requestBody(chat: BigInteger, message: BigInteger, now: Long): Value.Object {
        require(message.signum() > 0 && now > 0)
        return Value.Object(mapOf("type" to Value.Text("READ_MESSAGE"), "chatId" to Value.Integer(chat),
            "messageId" to Value.Integer(message), "mark" to Value.Integer(now.toBigInteger())))
    }
    internal fun result(reply: Packet): Mark? {
        if (reply.opcode != OPCODE || reply.command != 1) return null
        val f = reply.body.fields()
        if ("error" in f) return null
        val unread = f["unread"].integer()?.takeIf { it.signum() >= 0 } ?: return null
        val mark = f["mark"].integer()?.takeIf { it.signum() >= 0 } ?: return null
        return Mark(unread, mark)
    }
    internal class State(chats: List<ChatSummary> = emptyList()) {
        private val counts = chats.associate { it.id to it.unread }.toMutableMap()
        private val versions = mutableMapOf<BigInteger, Long>()
        @Synchronized fun unread(chat: BigInteger): BigInteger? = counts[chat]
        @Synchronized fun version(chat: BigInteger): Long = versions[chat] ?: 0
        @Synchronized fun invalidate(chat: BigInteger) {
            if (chat in counts) { counts[chat] = null; versions[chat] = version(chat) + 1 }
        }
        @Synchronized fun apply(chat: BigInteger, version: Long, mark: Mark) {
            if (version(chat) == version && chat in counts) counts[chat] = mark.unread
        }
        // An event does not report an exact count. Do not invent a zero.
        fun observe(packet: Packet, me: BigInteger?) {
            if (packet.command != 0 || packet.opcode != 130 || me == null) return
            val f = packet.body.fields()
            if (f["userId"].integer() == me) f["chatId"].integer()?.let(::invalidate)
        }
    }
    fun mark(network: Network, chat: ChatSummary, message: HistoryMessage?, state: State) {
        if (message == null || message.id.signum() <= 0 || message.time == null || message.removed) {
            println("READ.NO_MESSAGE"); return
        }
        val version = state.version(chat.id)
        val reply = try {
            network.request(OPCODE, requestBody(chat.id, message.id, System.currentTimeMillis()), 10000)
                .get(11, TimeUnit.SECONDS)
        } catch (_: Exception) { println("READ.UNCONFIRMED"); return }
        val value = result(reply)
        if (value == null) { println("READ.UNCONFIRMED"); return }
        state.apply(chat.id, version, value)
        println("READ.ACCEPTED; unread: ${state.unread(chat.id) ?: "?"}")
    }
}

internal object ChatSenderNames {
    internal fun parse(body: Value.Object, requested: Set<BigInteger>): Map<BigInteger, String> {
        val contacts = (body.fields["contacts"] as? Value.Array)?.values.orEmpty()
        return contacts.mapNotNull { item ->
            val id = ((item as? Value.Object)?.fields?.get("id") as? Value.Integer)?.value
            val name = ChatList.contactName(item)
            if (id != null && id in requested && name != null) id to name else null
        }.toMap()
    }
    fun load(network: Network, history: HistorySnapshot, chat: ChatSummary, me: BigInteger?): Map<BigInteger, String> {
        val ids = history.messages.mapNotNull { it.sender }.filter {
            it != me && it != chat.peerId && it.signum() > 0 && it.bitLength() <= 63
        }.distinct().take(32).toSet()
        if (ids.isEmpty()) return emptyMap()
        val reply = try {
            network.request(32, Value.Object(mapOf("contactIds" to Value.Array(ids.map { Value.Integer(it) }))), 10000)
                .get(11, TimeUnit.SECONDS)
        } catch (_: Exception) { println("SENDER_NAMES.UNAVAILABLE"); return emptyMap() }
        val body = reply.body as? Value.Object ?: return emptyMap()
        if (reply.command != 1 || reply.opcode != 32 || "error" in body.fields) return emptyMap()
        return parse(body, ids)
    }
}
