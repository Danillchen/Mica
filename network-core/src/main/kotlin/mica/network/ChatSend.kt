package mica.network

import mica.protocol.Packet
import mica.protocol.Value
import java.io.Console
import java.math.BigInteger
import java.util.concurrent.TimeUnit

internal enum class SendState { ACCEPTED, REJECTED, UNCONFIRMED }

internal object ChatSend {
    internal const val OPCODE = 64
    private const val MAX_BYTES = 4096

    internal fun validText(text: String): Boolean = text.isNotBlank() &&
        text.length <= MAX_BYTES && text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES &&
        text.none { Character.isISOControl(it) && it != '\n' && it != '\t' }

    internal fun validContent(
        text: String,
        attachmentCount: Int
    ): Boolean {

        if (attachmentCount !in 0..10) return false

        return if (attachmentCount == 0) {
            validText(text)
        } else {
            text.isEmpty() || validText(text)
        }
    }

    internal fun requestBody(
        chatId: BigInteger,
        text: String,
        cid: Long,
        attachments: List<Value.Object> = emptyList(),
        replyId: BigInteger? = null,
        marks: List<TextMark> = emptyList(),
        delivery: Delivery = Delivery()
    ): Value.Object {

        require(
            validContent(text, attachments.size) &&
                cid < 0
        )

        require(attachments.all { attachment ->

            val fields = attachment.fields

            when (
                (fields["_type"] as? Value.Text)?.value
            ) {

                "POLL" -> attachments.size == 1 && text.isEmpty() && ChatTools.validPoll(attachment)
                "STICKER" -> {
                    val id = (fields["stickerId"] as? Value.Integer)?.value
                    attachments.size == 1 && text.isEmpty() && fields.size == 2 &&
                        id != null && id.signum() > 0 && id.bitLength() <= 63
                }

                "VIDEO" -> ChatUpload.validMedia(fields, false)
                "AUDIO" -> attachments.size == 1 && text.isEmpty() && ChatUpload.validMedia(fields, true)
                "PHOTO" -> {

                    val token =
                        (fields["photoToken"]
                            as? Value.Text)?.value

                    !token.isNullOrBlank() &&
                        token.length <= 8192 &&
                        token.none {
                            Character.isISOControl(it)
                        }
                }

                "FILE" -> {

                    val id =
                        (fields["fileId"]
                            as? Value.Integer)?.value

                    id != null &&
                        id.signum() > 0 &&
                        id.bitLength() <= 64
                }

                else -> false
            }
        })
        return Value.Object(mapOf(
            "chatId" to Value.Integer(chatId),
            "message" to Value.Object(mapOf(
                "text" to Value.Text(text),
                "cid" to Value.Integer(cid.toBigInteger()),
                "elements" to MessageFeatures.elements(text, marks),
                "attaches" to Value.Array(attachments)
            ) + delivery.whenMillis?.let {
                require(it > 0)
                mapOf("delayedAttributes" to LocalContract.fields("timeToFire" to Value.Integer(it.toBigInteger()),
                    "notifySender" to Value.Bool(true)))
            }.orEmpty() + if (replyId == null) emptyMap() else mapOf(
                "link" to LocalContract.fields("type" to Value.Text("REPLY"), "messageId" to Value.Integer(replyId))
            )),
            "notify" to Value.Bool(delivery.notify)
        ))
    }


    internal fun result(reply: Packet, chatId: BigInteger, cid: Long): SendState {
        if (reply.opcode != OPCODE) return SendState.UNCONFIRMED
        val body = (reply.body as? Value.Object)?.fields ?: return SendState.UNCONFIRMED
        if (reply.command == 3 || body.containsKey("error")) return SendState.REJECTED
        if (reply.command != 1) return SendState.UNCONFIRMED
        // PyMax parses MSG_SEND as a message at the root. Also accept an explicit message object.
        val message = if (body.containsKey("message"))
            (body["message"] as? Value.Object)?.fields ?: return SendState.UNCONFIRMED
        else body
        val id = message["id"].chatNumericId() ?: return SendState.UNCONFIRMED
        if (id.signum() <= 0) return SendState.UNCONFIRMED
        for (fields in listOf(body, message)) {
            val returnedChat = fields["chatId"]
            if (returnedChat != null && returnedChat != Value.Nil && returnedChat.chatNumericId() != chatId)
                return SendState.UNCONFIRMED
            val returnedCid = fields["cid"]
            if (returnedCid != null && returnedCid != Value.Nil && returnedCid.chatNumericId() != cid.toBigInteger())
                return SendState.UNCONFIRMED
        }
        return SendState.ACCEPTED
    }

    // Explicit confirmation for every send. No retries or persistence.
    fun prompt(network: Network, chat: ChatSummary, console: Console, markRead: (() -> Unit)? = null): Boolean {
        val writable = chat.kind in setOf(ChatKind.DIALOG, ChatKind.GROUP)
        val prompt = if (writable) "Text to send (/read, Enter to go back): " else "Read-only chat (/read, Enter to go back): "
        val text = console.readLine(prompt) ?: return false
        if (network.state != ConnectionState.OPEN) return false
        if (text.isBlank()) return false
        if (text == "/read" && markRead != null) { markRead(); return true }
        if (!writable) { println("SEND.READ_ONLY"); return true }
        if (!validText(text)) { println("SEND.INVALID_TEXT (max 4096 UTF-8 bytes; one line)"); return true }
        val title = chat.title?.let(ChatList::safeTitle)?.takeIf { it.isNotBlank() } ?: "Unnamed chat"
        println("Recipient: $title")
        if (console.readLine("Send this message? Type YES: ") != "YES") {
            println("SEND.CANCELLED")
            return true
        }
        if (network.state != ConnectionState.OPEN) {
            println("SEND.NOT_ATTEMPTED; connection closed.")
            return false
        }
        val cid = -System.currentTimeMillis()
        val reply = try {
            val pending = network.request(OPCODE, requestBody(chat.id, text, cid), 10000)
            try {
                pending.get(11, TimeUnit.SECONDS)
            } catch (error: Exception) {
                pending.cancel(false)
                if (error is InterruptedException) Thread.currentThread().interrupt()
                throw error
            }
        } catch (_: Exception) {
            println("SEND.UNCONFIRMED (check history before sending again)")
            return false
        }
        return when (result(reply, chat.id, cid)) {
            SendState.ACCEPTED -> { println("SEND.ACCEPTED"); true }
            SendState.REJECTED -> { println("SEND.REJECTED"); true }
            SendState.UNCONFIRMED -> { println("SEND.UNCONFIRMED (check history before sending again)"); false }
        }
    }
}
