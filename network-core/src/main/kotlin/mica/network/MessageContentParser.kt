package mica.network

import mica.protocol.Value
import java.math.BigInteger

internal enum class MessageLinkKind {
    Forward,
    Reply
}

internal data class MessageLinkInfo(
    val kind: MessageLinkKind,
    val chatId: BigInteger?,
    val messageId: BigInteger?,
    val senderId: BigInteger?,
    val sourceName: String?,
    val previewText: String?
)

internal data class ParsedMessageContent(
    val text: String?,
    val attachments: List<ChatAttachment>,
    val hasAttachments: Boolean,
    val link: MessageLinkInfo?
)

internal object MessageContentParser {

    private const val MAX_DEPTH = 4
    private const val MAX_ATTACHMENTS = 32

    private fun Value?.fields():
        Map<String, Value> =
        (this as? Value.Object)?.fields.orEmpty()

    private fun Value?.text(): String? =
        (this as? Value.Text)?.value

    private fun Value?.safeLabel(): String? =
        text()
            ?.take(160)
            ?.filterNot {
                Character.isISOControl(it) ||
                    Character.getType(it) ==
                        Character.FORMAT.toInt()
            }
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    fun parse(
        fields: Map<String, Value>,
        source: String = "MESSAGE",
        fallbackText: String? = null
    ): ParsedMessageContent {

        return parseInternal(
            fields = fields,
            source = source,
            fallbackText = fallbackText,
            depth = 0
        )
    }

    private fun parseInternal(
        fields: Map<String, Value>,
        source: String,
        fallbackText: String?,
        depth: Int
    ): ParsedMessageContent {

        if (
            fields["status"].text() == "REMOVED"
        ) {
            return ParsedMessageContent(
                text = null,
                attachments = emptyList(),
                hasAttachments = false,
                link = null
            )
        }

        val ownText =
            fields["text"].text()
                ?: fallbackText

        val rawAttachments =
            fields["attaches"]

        AttachmentDiagnostics.inspect(
            rawAttachments,
            source
        )

        val ownAttachments =
            ChatAttachments.parse(rawAttachments)

        val linked =
            fields["link"].fields()

        val kind = when (
            linked["type"].text()
        ) {
            "FORWARD" -> MessageLinkKind.Forward
            "REPLY" -> MessageLinkKind.Reply
            else -> null
        }

        val original =
            linked["message"].fields()

        val linkedRemoved =
            original["status"].text() == "REMOVED"

        val link = kind?.let {

            MessageLinkInfo(
                kind = it,

                chatId =
                    linked["chatId"].chatNumericId(),

                messageId =
                    original["id"].chatNumericId()
                        ?: linked["messageId"]
                            .chatNumericId(),

                senderId =
                    original["sender"]
                        .chatNumericId(),

                sourceName =
                    linked["chatName"].safeLabel(),

                previewText =
                    if (linkedRemoved) null
                    else original["text"].safeLabel()
            )
        }

        if (
            kind != MessageLinkKind.Forward ||
            original.isEmpty() ||
            depth >= MAX_DEPTH ||
            linkedRemoved
        ) {
            return ParsedMessageContent(
                text = ownText,
                attachments = ownAttachments,
                hasAttachments =
                    ownAttachments.isNotEmpty(),
                link = link
            )
        }

        val forwarded = parseInternal(
            fields = original,
            source = "FORWARDED",
            fallbackText = null,
            depth = depth + 1
        )

        val text =
            listOfNotNull(
                ownText?.takeIf {
                    it.isNotBlank()
                },
                forwarded.text?.takeIf {
                    it.isNotBlank() &&
                        it != ownText
                }
            ).joinToString("\n\n")
                .takeIf { it.isNotBlank() }

        val attachments =
            (
                ownAttachments +
                    forwarded.attachments
            ).take(MAX_ATTACHMENTS)

        return ParsedMessageContent(
            text = text,
            attachments = attachments,
            hasAttachments =
                attachments.isNotEmpty(),
            link = link
        )
    }
}