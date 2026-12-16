package mica.android

import mica.network.chatNumericId
import mica.network.ChatMessageActions
import mica.protocol.Packet
import mica.network.AttachmentDiagnostics
import mica.network.ChatAttachments
import mica.protocol.Value
import java.math.BigInteger

internal data class ConversationEvent(
    val chatId: String,
    val message: ConversationMessage
)

internal object ConversationEvents {

    fun changes(packet: Packet, ownId: BigInteger?): List<ConversationEvent> {
        ChatMessageActions.deletedIds(packet)?.let { (chat, ids) ->
            return ids.map { ConversationEvent(chat, removed(it)) }
        }
        return listOfNotNull(parse(packet, ownId))
    }

    fun removed(id: String) = ConversationMessage(
        id, null, null, null, outgoing = false, removed = true, hasAttachments = false, partial = true
    )

    fun parse(
        packet: Packet,
        ownId: BigInteger?
    ): ConversationEvent? {

        if (
            packet.command != 0 ||
            packet.opcode !in setOf(128, ChatMessageActions.EDIT)
        ) return null

        val root = packet.body as? Value.Object
            ?: return null

        if ("error" in root.fields) return null

        val message = when (
            val nested = root.fields["message"]
        ) {
            null -> root
            is Value.Object -> nested
            else -> return null
        }

        val fields = message.fields



        val outerId = root.fields["chatId"]
        val innerId = fields["chatId"]

        val chatId = (outerId ?: innerId)
            .chatNumericId() ?: return null

        if (
            innerId != null &&
            innerId.chatNumericId() != chatId
        ) return null

        val id = fields["id"]
            .chatNumericId()
            ?.takeIf { it.signum() > 0 }
            ?: return null

        val timestamp =
            (fields["time"] as? Value.Integer)
                ?.value
                ?.takeIf {
                    it.signum() > 0 &&
                    it.bitLength() <= 63
                }
                ?.toLong()

        val status =
            (fields["status"] as? Value.Text)?.value

        if (status == "REMOVED") return ConversationEvent(chatId.toString(), removed(id.toString()))
        val edited = status == "EDITED" || packet.opcode == ChatMessageActions.EDIT
        if (timestamp == null && !edited) return null

        val sender =
            fields["sender"].chatNumericId()

        val content =
            mica.network.MessageContentParser.parse(
                fields = fields,
                source = "LIVE"
            )

        return ConversationEvent(
            chatId = chatId.toString(),
            message = ConversationMessage(
                id = id.toString(),
                senderId = sender?.toString(),
                time = timestamp,
                text = if (edited) (fields["text"] as? Value.Text)?.value else content.text,
                outgoing =
                    ownId != null &&
                    sender == ownId,
                removed = false,
                link = content.link,
                hasAttachments = content.hasAttachments,
                attachments = content.attachments,
                extras = mica.network.MessageFeatures.parse(fields),
                edited = edited,
                revision = fields["updateTime"].chatNumericId()
                    ?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }?.toLong(),
                partial = edited,
                preservesText = edited && "text" !in fields,
                clientId = fields["cid"].chatNumericId()?.takeIf { it.signum() < 0 && it.bitLength() <= 63 }?.toLong()
            )
        )
    }
}