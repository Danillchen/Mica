package mica.network

import mica.protocol.Value
import java.math.BigInteger
import java.net.URI

internal sealed class ChatAttachment {

    class Photo(
        val id: BigInteger,
        val baseUrl: String?,
        val previewUrl: String?,
        val width: Int?,
        val height: Int?
    ) : ChatAttachment()

    class Video(
        val id: BigInteger,
        val thumbnail: String?,
        val width: Int?,
        val height: Int?,
        val duration: Long?,
        val token: String?
    ) : ChatAttachment()

    class Audio(
        val id: BigInteger,
        val url: String?,
        val duration: Long?,
        val token: String?,
        val wave: ByteArray? = null
    ) : ChatAttachment()

    class File(
        val id: BigInteger,
        val name: String,
        val size: Long?,
        val token: String?
    ) : ChatAttachment()

    class Unsupported : ChatAttachment()
}

internal object ChatAttachments {

    private const val MAX_ATTACHMENTS = 32
    private const val MAX_URL_LENGTH = 8192
    private const val MAX_TOKEN_LENGTH = 8192
    private const val MAX_FILENAME_LENGTH = 255
    private const val MAX_DIMENSION = 32768

    private fun Value?.integer(): BigInteger? =
        (this as? Value.Integer)?.value

    private fun Value?.text(): String? =
        (this as? Value.Text)?.value

    private fun Value?.positiveId(): BigInteger? =
        integer()?.takeIf {
            it.signum() > 0 &&
                it.bitLength() <= 64
        }

    private fun Value?.nonNegativeLong(): Long? =
        integer()?.takeIf {
            it.signum() >= 0 &&
                it.bitLength() <= 63
        }?.toLong()

    private fun Value?.dimension(): Int? =
        integer()?.takeIf {
            it.signum() > 0 &&
                it <= MAX_DIMENSION.toBigInteger()
        }?.toInt()

    private fun Value?.safeToken(): String? =
        text()?.takeIf {
            it.isNotBlank() &&
                it.length <= MAX_TOKEN_LENGTH &&
                it.none { char ->
                    Character.isISOControl(char)
                }
        }

    private fun Value?.httpsUrl(): String? {
        val raw = text()?.takeIf {
            it.length <= MAX_URL_LENGTH &&
                it.none { char ->
                    Character.isISOControl(char)
                }
        } ?: return null

        return runCatching {
            val uri = URI(raw)

            if (
                !uri.scheme.equals(
                    "https",
                    ignoreCase = true
                ) ||
                uri.host.isNullOrBlank() ||
                uri.rawUserInfo != null ||
                uri.rawFragment != null
            ) {
                null
            } else {
                raw
            }
        }.getOrNull()
    }

    private fun Value?.safeFilename(): String {
        val original = text()
            ?.take(MAX_FILENAME_LENGTH)
            ?: return "File"

        val cleaned = original.map { char ->
            if (
                Character.isISOControl(char) ||
                Character.getType(char) ==
                    Character.FORMAT.toInt() ||
                char == '/' ||
                char == '\\' ||
                char == ':'
            ) {
                '_'
            } else {
                char
            }
        }.joinToString("").trim()

        return cleaned.takeIf {
            it.isNotBlank() &&
                it != "." &&
                it != ".."
        } ?: "File"
    }

    fun parse(value: Value?): List<ChatAttachment> {
        val items =
            (value as? Value.Array)?.values
                ?: return emptyList()

        return items
            .take(MAX_ATTACHMENTS)
            .map(::parseItem)
    }

    private fun parseItem(
        value: Value
    ): ChatAttachment {

        val fields =
            (value as? Value.Object)?.fields
                ?: return ChatAttachment.Unsupported()

        return when (fields["_type"].text()) {

            "PHOTO" -> {

                val id = fields["photoId"]
                    .positiveId()
                    ?: return ChatAttachment.Unsupported()

                ChatAttachment.Photo(
                    id = id,
                    baseUrl =
                        fields["baseUrl"].httpsUrl(),
                    previewUrl =
                        fields["previewUrl"].httpsUrl(),
                    width =
                        fields["width"].dimension(),
                    height =
                        fields["height"].dimension()
                )
            }

            "AUDIO", "VOICE" -> {
                val id = fields["audioId"].positiveId() ?: return ChatAttachment.Unsupported()
                ChatAttachment.Audio(id, fields["url"].httpsUrl(),
                    fields["duration"].nonNegativeLong(), fields["token"].safeToken(),
                    (fields["wave"] as? Value.Binary)?.bytes()?.takeIf { it.size in 2..1024 })
            }

            "VIDEO" -> {

                val id = fields["videoId"]
                    .positiveId()
                    ?: return ChatAttachment.Unsupported()

                ChatAttachment.Video(
                    id = id,
                    thumbnail =
                        fields["thumbnail"].httpsUrl(),
                    width =
                        fields["width"].dimension(),
                    height =
                        fields["height"].dimension(),
                    duration =
                        fields["duration"].nonNegativeLong(),
                    token =
                        fields["token"].safeToken()
                )
            }

            "FILE" -> {

                val id = fields["fileId"]
                    .positiveId()
                    ?: return ChatAttachment.Unsupported()

                ChatAttachment.File(
                    id = id,
                    name =
                        fields["name"].safeFilename(),
                    size =
                        fields["size"].nonNegativeLong(),
                    token =
                        fields["token"].safeToken()
                )
            }

            else -> ChatAttachment.Unsupported()
        }
    }
}