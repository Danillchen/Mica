package mica.android

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal object OutgoingAttachmentUploader {

    private const val BUFFER_SIZE = 65536
    private const val MAX_RESPONSE = 1048576

    internal data class Result(
        val status: Int,
        val body: String
    )

    internal fun validateUrl(
        raw: String,
        allowedHosts: Set<String>
    ): URI {

        require(raw.length in 1..8192)

        require(raw.none {
            Character.isISOControl(it)
        })

        val uri = URI(raw)

        val host = requireNotNull(
            uri.host
        ).lowercase(Locale.ROOT)

        require(
            uri.scheme.equals(
                "https",
                ignoreCase = true
            )
        )

        require(host in allowedHosts)

        require(uri.rawUserInfo == null)
        require(uri.rawFragment == null)

        require(uri.port == -1 || uri.port == 443)

        val addresses =
            InetAddress.getAllByName(host)

        require(addresses.isNotEmpty())

        require(addresses.all { address ->

            val bytes = address.address

            if (
                bytes.size != 4 ||
                address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                false
            } else {

                val a = bytes[0].toInt() and 255
                val b = bytes[1].toInt() and 255
                val c = bytes[2].toInt() and 255

                !(
                    a == 0 ||
                    a == 10 ||
                    a == 127 ||
                    a >= 224 ||
                    (a == 100 && b in 64..127) ||
                    (a == 169 && b == 254) ||
                    (a == 172 && b in 16..31) ||
                    (a == 192 && b == 168) ||
                    (a == 192 && b == 0) ||
                    (a == 198 && b in 18..19) ||
                    (a == 198 && b == 51 && c == 100) ||
                    (a == 203 && b == 0 && c == 113)
                )
            }
        })

        return uri
    }

    private fun copyExact(
        input: InputStream,
        output: OutputStream,
        size: Long,
        onProgress: (Long, Long) -> Unit
    ) {

        val buffer = ByteArray(BUFFER_SIZE)

        var uploaded = 0L
        var lastProgress = 0L

        onProgress(0L, size)

        while (uploaded < size) {

            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException()
            }

            val count = input.read(
                buffer,
                0,
                minOf(
                    buffer.size.toLong(),
                    size - uploaded
                ).toInt()
            )

            check(count > 0)

            output.write(buffer, 0, count)

            uploaded += count

            val now =
                android.os.SystemClock.elapsedRealtime()

            if (
                now - lastProgress >= 150L ||
                uploaded == size
            ) {
                lastProgress = now
                onProgress(uploaded, size)
            }
        }

        check(input.read() == -1)

        output.flush()
    }

    private fun readResponse(
        input: InputStream
    ): String {

        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)

        while (true) {

            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException()
            }

            val count = input.read(buffer)

            if (count < 0) break

            check(
                output.size() + count <=
                    MAX_RESPONSE
            )

            output.write(
                buffer,
                0,
                count
            )
        }

        return output.toString("UTF-8")
    }

    suspend fun upload(
        context: Context,
        attachment: OutgoingAttachment,
        url: String,
        allowedHosts: Set<String>,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Result = coroutineScope {
        val connection = AtomicReference<HttpsURLConnection?>()
        val disconnect = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                connection.getAndSet(null)?.disconnect()
            }
        }
        try {
            uploadInterruptibly(context, attachment, url, allowedHosts, connection, onProgress)
        } finally {
            disconnect.cancel()
        }
    }

    private suspend fun uploadInterruptibly(
        context: Context,
        attachment: OutgoingAttachment,
        url: String,
        allowedHosts: Set<String>,
        activeConnection: AtomicReference<HttpsURLConnection?>,
        onProgress: (Long, Long) -> Unit
    ): Result = runInterruptible(Dispatchers.IO) {

        require(
            attachment.uri.scheme == "content"
        )

        val size = requireNotNull(
            attachment.size
        )

        require(size > 0)

        require(
            OutgoingAttachmentLimits.acceptsSize(
                attachment.type,
                size
            )
        )

        val photo =
            attachment.type ==
                OutgoingAttachmentType.Photo

        if (photo) {
            require(
                OutgoingAttachmentLimits
                    .acceptsPhotoMimeType(
                        attachment.mimeType
                    )
            )
        }

        val uri = validateUrl(
            url,
            allowedHosts
        )

        val connection =
            uri.toURL()
                .openConnection(Proxy.NO_PROXY)
                as HttpsURLConnection

        activeConnection.set(connection)
        try {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()

            connection.setRequestProperty("User-Agent", MIMP_MEDIA_AGENT)
            connection.requestMethod = "POST"
            connection.doOutput = true

            connection.instanceFollowRedirects =
                false

            connection.connectTimeout = 15000
            connection.readTimeout = 60000
            connection.useCaches = false

            connection.setRequestProperty(
                "Accept-Encoding",
                "identity"
            )

            val boundary =
                "Mimp-" + UUID.randomUUID()

            val filename =
                URLEncoder.encode(
                    attachment.name,
                    "UTF-8"
                ).replace("+", "%20")

            val prefix: ByteArray

            val suffix: ByteArray

            if (photo) {

                connection.setRequestProperty(
                    "Content-Type",
                    "multipart/form-data; boundary=$boundary"
                )

                prefix = (
                    "--$boundary\r\n" +
                    "Content-Disposition: form-data; " +
                    "name=\"file\"; filename=\"$filename\"\r\n" +
                    "Content-Type: ${attachment.mimeType}\r\n\r\n"
                ).toByteArray(Charsets.UTF_8)

                suffix =
                    "\r\n--$boundary--\r\n"
                        .toByteArray(Charsets.UTF_8)

            } else {

                connection.setRequestProperty(
                    "Content-Type",
                    "application/octet-stream"
                )

                connection.setRequestProperty(
                    "Content-Disposition",
                    "attachment; filename=$filename"
                )

                connection.setRequestProperty(
                    "Content-Range",
                    (if (attachment.type == OutgoingAttachmentType.File) "" else "bytes ") + "0-${size - 1}/$size"
                )

                prefix = ByteArray(0)
                suffix = ByteArray(0)
            }

            connection.setFixedLengthStreamingMode(
                size +
                    prefix.size.toLong() +
                    suffix.size.toLong()
            )

            val input =
                requireNotNull(
                    context.contentResolver
                        .openInputStream(
                            attachment.uri
                        )
                )

            input.use { source ->

                connection.outputStream.use { output ->

                    output.write(prefix)

                    copyExact(
                        source,
                        output,
                        size,
                        onProgress
                    )

                    output.write(suffix)
                    output.flush()
                }
            }

            val status =
                connection.responseCode

            check(status == 200 || (attachment.type == OutgoingAttachmentType.Video && status == 201))

            val body =
                if (photo) {

                    connection.inputStream.use {
                        readResponse(it)
                    }

                } else {
                    ""
                }

            Result(
                status = status,
                body = body
            )

        } finally {
            activeConnection.compareAndSet(connection, null)
            connection.disconnect()
        }
    }

    internal fun photoToken(
        uploadUrl: String,
        responseBody: String
    ): String {

        require(
            responseBody.length <= MAX_RESPONSE
        )

        val photos =
            JSONObject(responseBody)
                .getJSONObject("photos")

        val uri =
            Uri.parse(uploadUrl)

        val requestedId =
            uri.getQueryParameter("photos")
                ?: uri.getQueryParameter("photoIds")

        val id = requestedId ?: run {

            require(photos.length() == 1)

            photos.keys().next()
        }

        val token =
            photos.getJSONObject(id)
                .getString("token")

        require(token.isNotBlank())
        require(token.length <= 8192)

        require(token.none {
            Character.isISOControl(it)
        })

        return token
    }
}
internal suspend fun <T> withUploadConnection(
    checkConnection: () -> Unit,
    upload: suspend () -> T
): T = coroutineScope {
    checkConnection()
    val monitor = launch {
        while (isActive) {
            delay(250)
            checkConnection()
        }
    }
    try {
        upload()
    } finally {
        monitor.cancel()
    }
}
