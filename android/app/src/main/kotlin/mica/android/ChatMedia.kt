package mica.android

import mica.network.ChatAttachment
import mica.protocol.Value

internal object ChatMedia {
    const val VIDEO_PLAY = 83
    const val AUDIO_PLAY = 301

    fun request(chatId: String, messageId: String, attachment: ChatAttachment): Value.Object {
        val fields = mutableMapOf<String, Value>(
            "chatId" to Value.Integer(chatId.toBigInteger()),
            "messageId" to Value.Integer(messageId.toBigInteger())
        )
        val token = when (attachment) {
            is ChatAttachment.Video -> {
                fields["videoId"] = Value.Integer(attachment.id)
                attachment.token
            }
            is ChatAttachment.Audio -> {
                fields["audioId"] = Value.Integer(attachment.id)
                attachment.token
            }
            else -> error("Expected media")
        }
        token?.let { fields["token"] = Value.Text(it) }
        return Value.Object(fields)
    }

    private val videoHost = Regex("""maxvd[0-9]{1,6}\.okcdn\.ru""")
    private val audioHost = Regex("""a[0-9]{0,3}\.oneme\.ru""")
    fun allowed(link: String, audio: Boolean): Boolean {
        if (link.length !in 10..16384 || link.any(Char::isISOControl)) return false
        val uri = runCatching { java.net.URI(link) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme.equals("https", true) && uri.rawUserInfo == null && uri.rawFragment == null &&
            uri.port in listOf(-1, 443) && (if (audio) audioHost else videoHost).matches(host)
    }

    fun select(body: Value.Object?, audio: Boolean): String? {
        val formats = if (audio) listOf("opus", "OPUS", "mp3", "url")
            else listOf("MP4_720", "MP4_480", "MP4_360", "MP4_240", "MP4_1080", "MP4_144", "url")
        return formats.firstNotNullOfOrNull { key ->
            (body?.fields?.get(key) as? Value.Text)?.value?.takeIf { allowed(it, audio) }
        }
    }
}
