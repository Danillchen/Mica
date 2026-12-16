package mica.network

import mica.protocol.Value
import java.net.URI
import java.util.Locale

internal object AttachmentDiagnostics {

    private val seen =
        linkedSetOf<String>()

    private val seenHosts =
        linkedSetOf<String>()

    private fun inspectHost(
        value: Value?,
        field: String,
        type: String
    ) {
        val raw =
            (value as? Value.Text)?.value
                ?: return

        if (raw.length > 8192) return

        val uri = runCatching {
            URI(raw)
        }.getOrNull() ?: return

        if (
            !uri.scheme.equals(
                "https",
                ignoreCase = true
            ) ||
            uri.rawUserInfo != null ||
            uri.port !in listOf(-1, 443)
        ) return

        val host = uri.host
            ?.lowercase(Locale.ROOT)
            ?: return

        if (
            host.length > 253 ||
            !host.contains('.') ||
            !host.matches(
                Regex("[a-z0-9.-]+")
            )
        ) return

        val signature =
            "$type|$field|$host"

        if (signature in seenHosts) return

        if (seenHosts.size >= 128) return

        seenHosts.add(signature)

        println(
            "MICA_ATTACHMENT_HOST " +
                "type=$type " +
                "field=$field " +
                "host=$host"
        )
    }

    private val knownTypes = setOf(
        "PHOTO",
        "IMAGE",
        "FILE",
        "DOCUMENT",
        "VIDEO",
        "AUDIO",
        "VOICE",
        "STICKER",
        "GIF",
        "CONTACT",
        "LOCATION",
        "LINK"
    )

    private val knownFields = setOf(
        "type",
        "_type",
        "attachType",
        "id",
        "photoId",
        "fileId",
        "videoId",
        "audioId",
        "stickerId",
        "url",
        "baseUrl",
        "previewUrl",
        "thumbnailUrl",
        "downloadUrl",
        "name",
        "fileName",
        "filename",
        "size",
        "fileSize",
        "width",
        "height",
        "duration",
        "mimeType",
        "contentType",
        "token",
        "accessToken",
        "photo",
        "file",
        "video",
        "audio",
        "preview",
        "thumbnail",
        "metadata",
        "payload"
    )

    private fun valueType(value: Value): String =
        when (value) {
            is Value.Integer -> "Integer"
            is Value.Text -> "Text"
            is Value.Object -> "Object"
            is Value.Array -> "Array"
            is Value.Bool -> "Bool"
            Value.Nil -> "Nil"
            else -> "Other"
        }

    private fun schema(
        value: Value,
        depth: Int = 0
    ): String {

        if (
            value !is Value.Object ||
            depth >= 2
        ) {
            return valueType(value)
        }

        return value.fields.entries
            .sortedBy { it.key }
            .take(32)
            .joinToString(
                separator = ",",
                prefix = "[",
                postfix = "]"
            ) { entry ->

                val key =
                    if (entry.key in knownFields)
                        entry.key
                    else
                        "otherField"

                val type =
                    schema(entry.value, depth + 1)

                "$key:$type"
            }
    }

    @Synchronized
    fun inspect(
        value: Value?,
        source: String
    ) {
        val attachments =
            (value as? Value.Array)?.values
                ?: return

        for (attachment in attachments.take(16)) {

            val fields =
                (attachment as? Value.Object)
                    ?.fields.orEmpty()

            val rawType = (
                fields["_type"]
                    ?: fields["type"]
                    ?: fields["attachType"]
            ) as? Value.Text

            val normalizedType =
                rawType?.value?.uppercase()

            val type =
                if (normalizedType in knownTypes)
                    normalizedType
                else
                    "UNKNOWN"

            when (type) {

                "PHOTO" -> {
                    inspectHost(
                        fields["baseUrl"],
                        "baseUrl",
                        "PHOTO"
                    )

                    inspectHost(
                        fields["previewUrl"],
                        "previewUrl",
                        "PHOTO"
                    )
                }

                "VIDEO" -> {
                    inspectHost(
                        fields["thumbnail"],
                        "thumbnail",
                        "VIDEO"
                    )
                }
            }

            val structure = schema(attachment)

            val signature =
                "$source|$type|$structure"

            if (signature in seen) continue

            if (seen.size >= 128) continue

            seen.add(signature)

            println(
                "MICA_ATTACHMENT_SCHEMA " +
                    "source=$source " +
                    "type=$type " +
                    "fields=$structure"
            )
        }
    }
}