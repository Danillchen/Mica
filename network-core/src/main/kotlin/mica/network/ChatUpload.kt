package mica.network

import mica.protocol.Value
import mica.protocol.Packet
import java.math.BigInteger
import java.net.URI

internal object ChatUpload {

    const val PHOTO_OPCODE = 80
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