package mica.network

import mica.protocol.Packet
import mica.protocol.Value
import java.math.BigInteger
import java.net.URI

internal object ChatFileDownload {

    const val OPCODE = 88

    private const val MAX_URL_LENGTH = 8192

    internal class DownloadInfo(
        val url: String
    )

    fun requestBody(
        chatId: BigInteger,
        messageId: BigInteger,
        fileId: BigInteger
    ): Value.Object {

        require(chatId.bitLength() <= 64)

        require(
            messageId.signum() > 0 &&
                messageId.bitLength() <= 64
        )

        require(
            fileId.signum() > 0 &&
                fileId.bitLength() <= 64
        )

        return Value.Object(
            mapOf(
                "chatId" to
                    Value.Integer(chatId),

                "messageId" to
                    Value.Integer(messageId),

                "fileId" to
                    Value.Integer(fileId)
            )
        )
    }

    private fun validateUrl(
        value: Value?
    ): String? {

        val raw =
            (value as? Value.Text)?.value
                ?: return null

        if (
            raw.isBlank() ||
            raw.length > MAX_URL_LENGTH ||
            raw.any {
                Character.isISOControl(it)
            }
        ) return null

        val uri = runCatching {
            URI(raw)
        }.getOrNull() ?: return null

        if (
            !uri.scheme.equals(
                "https",
                ignoreCase = true
            ) ||
            uri.host.isNullOrBlank() ||
            uri.rawUserInfo != null ||
            uri.rawFragment != null ||
            uri.port !in listOf(-1, 443)
        ) return null

        return raw
    }

    fun result(
        reply: Packet
    ): DownloadInfo? {

        if (
            reply.opcode != OPCODE ||
            reply.command != 1
        ) return null

        val fields =
            (reply.body as? Value.Object)
                ?.fields ?: return null

        if ("error" in fields) return null

        val url = validateUrl(
            fields["url"]
        ) ?: return null

        return DownloadInfo(
            url = url
        )
    }
}