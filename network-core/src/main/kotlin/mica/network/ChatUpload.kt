package mica.network

import mica.protocol.Value
import mica.protocol.Packet
import java.math.BigInteger
import java.net.URI

internal object ChatUpload {

    const val PHOTO_OPCODE = 80
    const val MEDIA_OPCODE = 82
    const val FILE_OPCODE = 87
    const val READY_OPCODE = 136

    internal class PhotoTarget(
        val url: String
    )

    internal class FileTarget(
        val url: String,
        val fileId: BigInteger
    )

    private fun number(
        value: Long
    ): Value.Integer =
        Value.Integer(value.toBigInteger())

    fun requestBody(): Value.Object =
        Value.Object(
            mapOf(
                "count" to number(1),
                "type" to number(0),
                "uploaderType" to number(0),
                "profile" to Value.Bool(false)
            )
        )

    private fun safeUrl(
        value: Value?
    ): String? {

        val raw =
            (value as? Value.Text)?.value
                ?: return null

        if (
            raw.length !in 1..8192 ||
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

    private fun positiveId(
        value: Value?
    ): BigInteger? =
        value.chatNumericId()?.takeIf {
            it.signum() > 0 &&
                it.bitLength() <= 64
        }

    fun photoTarget(
        packet: Packet
    ): PhotoTarget? {

        if (
            packet.opcode != PHOTO_OPCODE ||
            packet.command != 1
        ) return null

        val fields =
            (packet.body as? Value.Object)
                ?.fields ?: return null

        if ("error" in fields) return null

        val url =
            safeUrl(fields["url"])
                ?: return null

        return PhotoTarget(url)
    }

    fun fileTarget(
        packet: Packet
    ): FileTarget? {

        if (
            packet.opcode != FILE_OPCODE ||
            packet.command != 1
        ) return null

        val fields =
            (packet.body as? Value.Object)
                ?.fields ?: return null

        if ("error" in fields) return null

        val info =
            (fields["info"] as? Value.Array)
                ?.values?.singleOrNull()
                as? Value.Object
                ?: return null

        val url =
            safeUrl(info.fields["url"])
                ?: return null

        val fileId =
            positiveId(info.fields["fileId"])
                ?: return null

        return FileTarget(
            url = url,
            fileId = fileId
        )
    }

    internal class MediaTarget(
        val url: String,
        val id: BigInteger,
        val token: String
    )

    fun mediaRequest(voice: Boolean): Value.Object = Value.Object(requestBody().fields + mapOf(
        "type" to number(if (voice) 2 else 0), "uploaderType" to number(1)))

    fun mediaTarget(packet: Packet): MediaTarget? {
        if (packet.command != 1 || packet.opcode != MEDIA_OPCODE) return null
        val fields = (packet.body as? Value.Object)?.fields ?: return null
        if ("error" in fields) return null
        val info = ((fields["info"] as? Value.Array)?.values?.singleOrNull() as? Value.Object)?.fields ?: return null
        val url = safeUrl(info["url"]) ?: return null
        val id = positiveId(info["videoId"]) ?: return null
        val token = (info["token"] as? Value.Text)?.value?.takeIf {
            it.isNotBlank() && it.length <= 8192 && it.none(Char::isISOControl)
        } ?: return null
        return MediaTarget(url, id, token)
    }

    fun mediaAttachment(target: MediaTarget, voiceDuration: Long? = null, wave: ByteArray? = null): Value.Object {
        val fields = mutableMapOf<String, Value>("token" to Value.Text(target.token))
        if (voiceDuration == null) {
            fields["_type"] = Value.Text("VIDEO")
            fields["videoId"] = Value.Integer(target.id)
            fields["videoType"] = number(0)
        } else {
            require(voiceDuration in 1..600_000 && wave?.size == 80)
            fields["_type"] = Value.Text("AUDIO")
            fields["audioId"] = Value.Integer(target.id)
            fields["duration"] = number(voiceDuration)
            fields["wave"] = Value.Binary(requireNotNull(wave))
        }
        return Value.Object(fields)
    }

    fun validMedia(fields: Map<String, Value>, voice: Boolean): Boolean {
        val token = (fields["token"] as? Value.Text)?.value ?: return false
        if (token.isBlank() || token.length > 8192 || token.any(Char::isISOControl)) return false
        return if (voice) {
            fields.size == 5 && positiveId(fields["audioId"]) != null &&
                (fields["duration"] as? Value.Integer)?.value?.let { it in BigInteger.ONE..600000.toBigInteger() } == true &&
                (fields["wave"] as? Value.Binary)?.bytes()?.size == 80
        } else fields.size == 4 && positiveId(fields["videoId"]) != null && fields["videoType"] == number(0)
    }

    fun readyFileId(
        packet: Packet
    ): BigInteger? {

        if (packet.opcode != READY_OPCODE) {
            return null
        }

        val fields =
            (packet.body as? Value.Object)
                ?.fields ?: return null

        if ("error" in fields) return null

        return positiveId(
            fields["fileId"]
        )
    }

    fun photoAttachment(
        token: String
    ): Value.Object {

        require(token.isNotBlank())
        require(token.length <= 8192)

        require(token.none {
            Character.isISOControl(it)
        })

        return Value.Object(
            mapOf(
                "_type" to Value.Text("PHOTO"),
                "photoToken" to Value.Text(token)
            )
        )
    }

    fun fileAttachment(
        fileId: BigInteger
    ): Value.Object {

        require(fileId.signum() > 0)
        require(fileId.bitLength() <= 64)

        return Value.Object(
            mapOf(
                "_type" to Value.Text("FILE"),
                "fileId" to Value.Integer(fileId)
            )
        )
    }
}