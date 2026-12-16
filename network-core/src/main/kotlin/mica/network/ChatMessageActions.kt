package mica.network

import java.math.BigInteger
import mica.protocol.Packet
import mica.protocol.Value

internal object ChatMessageActions {
    const val DELETE = 66
    const val EDIT = 67
    const val DELETE_EVENT = 142

    fun forwardBody(destination: BigInteger, source: BigInteger, id: BigInteger, cid: Long) =
        LocalContract.fields(
            "chatId" to Value.Integer(destination),
            "notify" to Value.Bool(true),
            "message" to LocalContract.fields(
                "cid" to Value.Integer(cid.toBigInteger()),
                "attaches" to Value.Array(emptyList()),
                "link" to LocalContract.fields(
                    "type" to Value.Text("FORWARD"),
                    "chatId" to Value.Integer(source),
                    "messageId" to Value.Text(id.toString())
                )
            )
        )

    fun editBody(chat: BigInteger, id: BigInteger, text: String, marks: List<TextMark> = emptyList()) = LocalContract.fields(
        "chatId" to Value.Integer(chat), "messageId" to Value.Integer(id),
        "text" to Value.Text(text), "elements" to MessageFeatures.elements(text, marks)
    )

    fun deleteBody(chat: BigInteger, ids: List<BigInteger>, forMe: Boolean) = LocalContract.fields(
        "chatId" to Value.Integer(chat), "messageIds" to Value.Array(ids.map { Value.Integer(it) }),
        "forMe" to Value.Bool(forMe)
    )

    fun result(reply: Packet, opcode: Int): SendState {
        if (reply.opcode != opcode) return SendState.UNCONFIRMED
        val body = (reply.body as? Value.Object)?.fields ?: return SendState.UNCONFIRMED
        return when {
            reply.command == 3 || "error" in body -> SendState.REJECTED
            reply.command == 1 -> SendState.ACCEPTED
            else -> SendState.UNCONFIRMED
        }
    }

    fun deletedIds(packet: Packet): Pair<String, List<String>>? {
        if (packet.opcode != DELETE_EVENT || packet.command != 0) return null
        val fields = (packet.body as? Value.Object)?.fields ?: return null
        if ("error" in fields) return null
        val nested = ((fields["chat"] as? Value.Object)?.fields?.get("id")).chatNumericId()
        val outer = fields["chatId"].chatNumericId()
        if (nested != null && outer != null && nested != outer) return null
        val chat = nested ?: outer ?: return null
        val ids = (fields["messageIds"] as? Value.Array)?.values.orEmpty()
            .mapNotNull { it.chatNumericId()?.takeIf { id -> id.signum() > 0 }?.toString() }.distinct()
        return (chat.toString() to ids).takeIf { ids.isNotEmpty() }
    }
}
