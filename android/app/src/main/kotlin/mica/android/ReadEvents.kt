package mica.android

import mica.protocol.Packet
import mica.protocol.Value
import mica.network.chatNumericId
import java.math.BigInteger

internal data class ReadEvent(
    val chatId: String,
    val userId: BigInteger,
    val ownRead: Boolean,
    val mark: Long? = null,
    val unread: Int? = null,
    val setAsUnread: Boolean? = null
)

internal object ReadEvents {

    const val OPCODE = 130

    fun parse(
        packet: Packet,
        ownId: BigInteger?,
        diagnostics: (String) -> Unit = {}
    ): ReadEvent? {

        if (
            packet.command != 0 ||
            packet.opcode != OPCODE ||
            ownId == null
        ) return null

        val fields =
            (packet.body as? Value.Object)
                ?.fields ?: return null

        if ("error" in fields) return null

        // Temporary diagnostics: schema only.
        // Never log field values or message content.

        val schema = fields.entries
            .sortedBy { it.key }
            .take(32)
            .joinToString(",") { entry ->

                val key = entry.key
                    .take(48)
                    .map {
                        if (
                            it.isLetterOrDigit() ||
                            it == '_'
                        ) it else '_'
                    }
                    .joinToString("")

                val type = when (entry.value) {
                    is Value.Integer -> "Integer"
                    is Value.Text -> "Text"
                    is Value.Object -> "Object"
                    is Value.Array -> "Array"
                    is Value.Bool -> "Bool"
                    Value.Nil -> "Nil"
                    else -> "Other"
                }

                "$key:$type"
            }

        diagnostics(
            "READ_EVENT_SCHEMA $schema"
        )

        val chatId = fields["chatId"]
            .chatNumericId() ?: return null

        val userId = fields["userId"]
            .chatNumericId()
            ?.takeIf { it.signum() > 0 }
            ?: return null

        val mark =
            (fields["mark"] as? Value.Integer)
                ?.value
                ?.takeIf {
                    it.signum() >= 0 &&
                    it.bitLength() <= 63
                }
                ?.toLong()

        val unread =
            (fields["unread"] as? Value.Integer)
                ?.value
                ?.takeIf { it.signum() >= 0 }
                ?.coerceAtMost(
                    Int.MAX_VALUE.toBigInteger()
                )
                ?.toInt()

        val setAsUnread =
            (fields["setAsUnread"] as? Value.Bool)
                ?.value

        // Classify mark without logging its value.

        val markType = when {
            mark == null -> "MISSING"

            mark == 0L -> "ZERO"

            mark in 946684800000L..
                (System.currentTimeMillis() + 86400000L) ->
                "TIMESTAMP_MS_LIKE"

            mark in 946684800L..
                (System.currentTimeMillis() / 1000L + 86400L) ->
                "TIMESTAMP_SEC_LIKE"

            else -> "OTHER"
        }

        diagnostics(
            "READ_EVENT_META own=${userId == ownId} " +
                "markType=$markType " +
                "hasUnread=${unread != null} " +
                "setAsUnread=$setAsUnread"
        )

        return ReadEvent(
            chatId = chatId.toString(),
            userId = userId,
            ownRead = userId == ownId,
            mark = mark,
            unread = unread,
            setAsUnread = setAsUnread
        )
    }
}