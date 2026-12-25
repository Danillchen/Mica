package mica.android

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal object AttachmentFileLoader {

    private const val MAX_FILE_SIZE =
        512L * 1024L * 1024L

    private const val MIN_FREE_SPACE =
        32L * 1024L * 1024L

    private const val BUFFER_SIZE =
        64 * 1024

    private const val DIRECTORY =
        "mica-attachments"

    private val allowedHosts = setOf(
        "fd2.oneme.ru"
    )

    private val permits = Semaphore(2)

    private fun diagnostic(message: String) {
        NetDiagnostics.write(
            "FILE_DOWNLOAD_$message"
        )
    }

    internal class DownloadedFile(
        val file: File,
        val displayName: String,
        val size: Long
    )

    internal data class Progress(
        val downloaded: Long,
        val total: Long?
    ) {

        val fraction: Float?
            get() = total
                ?.takeIf { it > 0 }
                ?.let {
                    (downloaded.toDouble() / it)
                        .coerceIn(0.0, 1.0)
                        .toFloat()
                }
    }

    private fun isPublicAddress(
        address: InetAddress
    ): Boolean {

        if (
            address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) return false

        val bytes = address.address

        // IPv4-only until IPv6 validation is added.

        if (bytes.size != 4) return false

        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff

        return !(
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

    private fun validateUrl(
        raw: String
    ): URI? {

        if (
            raw.length > 8192 ||
            raw.any {
                Character.isISOControl(it)
            }
        ) return null

        val uri = runCatching {
            URI(raw)
        }.getOrNull() ?: return null

        val host =
            uri.host?.lowercase(
                java.util.Locale.ROOT
            ) ?: return null

        if (
            !uri.scheme.equals(
                "https",
                ignoreCase = true
            ) ||
            host !in allowedHosts ||
            uri.rawUserInfo != null ||
            uri.rawFragment != null ||
            uri.port !in listOf(-1, 443)
        ) return null

        val addresses =
            InetAddress.getAllByName(host)

        if (
            addresses.isEmpty() ||
            addresses.any {
                !isPublicAddress(it)
            }
        ) return null

        return uri
    }

    suspend fun download(
        context: Context,
        url: String,
        displayName: String,
        expectedSize: Long?,
        onProgress: (Progress) -> Unit = {}
    ): DownloadedFile? = permits.withPermit {

        if (
            expectedSize != null &&
            (
                expectedSize < 0 ||
                expectedSize > MAX_FILE_SIZE
            )
        ) {
            return@withPermit null
        }

        var temporaryFile: File? = null
        var completedFile: File? = null
        var reservation: java.io.Closeable? = null

        try {

            val result = runInterruptible(
                Dispatchers.IO
            ) {

                diagnostic("VALIDATION_START")

                val uri = validateUrl(url)
                    ?: run {
                        diagnostic("REJECT URL_OR_DNS")
                        return@runInterruptible null
                    }

                diagnostic("VALIDATION_OK")

                val directory = File(
                    context.applicationContext.cacheDir,
                    DIRECTORY
                )

                if (
                    !directory.isDirectory &&
                    !directory.mkdirs()
                ) {
                    return@runInterruptible null
                }

                val requiredSpace =
                    (expectedSize ?: MAX_FILE_SIZE) +
                        MIN_FREE_SPACE

                if (
                    directory.usableSpace <
                    requiredSpace
                ) {
                    diagnostic("REJECT DISK_SPACE")
                    return@runInterruptible null
                }

                reservation = MediaCache.documents(context).reserve(expectedSize ?: MAX_FILE_SIZE)
                if (reservation == null) {
                    diagnostic("REJECT CACHE_LIMIT")
                    return@runInterruptible null
                }

                val uniqueId =
                    UUID.randomUUID().toString()

                val partial = File(
                    directory,
                    "$uniqueId.part"
                )

                val destination = File(
                    directory,
                    "$uniqueId.bin"
                )

                temporaryFile = partial

                val connection =
                    uri.toURL()
                        .openConnection(Proxy.NO_PROXY)
                        as? HttpsURLConnection
                        ?: return@runInterruptible null

                try {

                    connection.apply {

                        setRequestProperty("User-Agent", MIMP_MEDIA_AGENT)
                        requestMethod = "GET"

                        instanceFollowRedirects = false

                        connectTimeout = 15000
                        readTimeout = 30000

                        useCaches = false

                        setRequestProperty(
                            "Accept-Encoding",
                            "identity"
                        )

                        setRequestProperty(
                            "Accept",
                            "application/octet-stream, */*"
                        )
                    }

                    val status = connection.responseCode

                    diagnostic("HTTP status=$status")

                    if (status in 300..399) {

                        val redirectHost = runCatching {
                            val location =
                                connection.getHeaderField(
                                    "Location"
                                )

                            if (location == null) {
                                null
                            } else {
                                uri.resolve(location).host
                            }
                        }.getOrNull()

                        val safeHost =
                            redirectHost?.takeIf {
                                it.length <= 253 &&
                                it.matches(
                                    Regex("[A-Za-z0-9.-]+")
                                )
                            } ?: "unknown"

                        diagnostic(
                            "REDIRECT host=$safeHost"
                        )
                    }

                    if (status != 200) {
                        diagnostic("REJECT HTTP_STATUS")
                        return@runInterruptible null
                    }

                    val encoding =
                        connection.contentEncoding

                    val encodingLabel = when (
                        encoding?.lowercase(
                            java.util.Locale.ROOT
                        )
                    ) {
                        null -> "none"
                        "identity" -> "identity"
                        "gzip" -> "gzip"
                        "br" -> "br"
                        "deflate" -> "deflate"
                        else -> "other"
                    }

                    diagnostic(
                        "ENCODING value=$encodingLabel"
                    )

                    if (
                        encoding != null &&
                        !encoding.equals(
                            "identity",
                            ignoreCase = true
                        )
                    ) {
                        return@runInterruptible null
                    }

                    val contentLength =
                        connection.contentLengthLong
                            .takeIf { it >= 0 }

                    diagnostic(
                        "LENGTH expected=$expectedSize " +
                            "actual=$contentLength"
                    )

                    if (
                        contentLength != null &&
                        contentLength > MAX_FILE_SIZE
                    ) {
                        return@runInterruptible null
                    }

                    if (
                        expectedSize != null &&
                        contentLength != null &&
                        expectedSize != contentLength
                    ) {
                        diagnostic("REJECT SIZE_MISMATCH")
                        return@runInterruptible null
                    }

                    val totalSize =
                        contentLength ?: expectedSize

                    var downloaded = 0L
                    var lastProgress = 0L

                    val buffer =
                        ByteArray(BUFFER_SIZE)

                    onProgress(
                        Progress(0L, totalSize)
                    )

                    connection.inputStream.use {
                        input ->

                        FileOutputStream(partial).use {
                            output ->

                            while (true) {

                                if (
                                    Thread.currentThread()
                                        .isInterrupted
                                ) {
                                    throw InterruptedException()
                                }

                                val count =
                                    input.read(buffer)

                                if (count < 0) break

                                downloaded += count

                                if (
                                    downloaded > (expectedSize ?: MAX_FILE_SIZE) ||
                                    (
                                        totalSize != null &&
                                        downloaded > totalSize
                                    )
                                ) {
                                    return@runInterruptible null
                                }

                                if (
                                    directory.usableSpace <
                                    MIN_FREE_SPACE
                                ) {
                                    return@runInterruptible null
                                }

                                output.write(
                                    buffer,
                                    0,
                                    count
                                )

                                val now =
                                    android.os.SystemClock
                                        .elapsedRealtime()

                                if (
                                    now - lastProgress >= 150L
                                ) {

                                    lastProgress = now

                                    onProgress(
                                        Progress(
                                            downloaded,
                                            totalSize
                                        )
                                    )
                                }
                            }

                            output.flush()
                        }
                    }

                    diagnostic(
                        "RECEIVED bytes=$downloaded " +
                            "expected=$totalSize"
                    )

                    if (
                        totalSize != null &&
                        downloaded != totalSize
                    ) {
                        diagnostic("REJECT INCOMPLETE")
                        return@runInterruptible null
                    }

                    if (!partial.renameTo(destination)) {
                        diagnostic("REJECT RENAME_FAILED")
                        return@runInterruptible null
                    }

                    temporaryFile = null
                    completedFile = destination

                    onProgress(
                        Progress(
                            downloaded,
                            downloaded
                        )
                    )

                    DownloadedFile(
                        file = destination,
                        displayName = safeAttachmentDisplayName(displayName),
                        size = downloaded
                    )

                } finally {
                    connection.disconnect()
                }
            }

            if (result == null) {
                NetDiagnostics.write(
                    "FILE_DOWNLOAD FAILED"
                )
            } else {
                NetDiagnostics.write(
                    "FILE_DOWNLOAD COMPLETE"
                )
            }

            result

        } catch (error: CancellationException) {

            completedFile?.delete()
            throw error

        } catch (error: Exception) {

            diagnostic(
                "EXCEPTION type=" +
                    error.javaClass.simpleName
            )

            var cause: Throwable? = error
            var depth = 0

            while (cause != null && depth < 8) {

                val current = cause

                val message = current.message
                    .orEmpty()
                    .lowercase(java.util.Locale.ROOT)

                val reason = when {

                    "trust anchor" in message ->
                        "TRUST_ANCHOR"

                    "certificate expired" in message ->
                        "CERTIFICATE_EXPIRED"

                    "certificate_unknown" in message ->
                        "CERTIFICATE_UNKNOWN"

                    "certification path" in message ->
                        "CERTIFICATION_PATH"

                    "certificate verify" in message ->
                        "CERTIFICATE_VERIFY"

                    "hostname" in message ->
                        "HOSTNAME_VERIFICATION"

                    "protocol_version" in message ->
                        "PROTOCOL_VERSION"

                    "handshake_failure" in message ->
                        "HANDSHAKE_FAILURE"

                    "renegotiation" in message ->
                        "RENEGOTIATION"

                    "no shared cipher" in message ->
                        "NO_SHARED_CIPHER"

                    "connection reset" in message ->
                        "CONNECTION_RESET"

                    "internal_error" in message ->
                        "TLS_INTERNAL_ERROR"

                    "unexpected_message" in message ->
                        "UNEXPECTED_MESSAGE"

                    "bad_certificate" in message ->
                        "BAD_CERTIFICATE"

                    else -> "UNCLASSIFIED"
                }

                diagnostic(
                    "TLS_CAUSE depth=$depth " +
                        "type=${current.javaClass.simpleName} " +
                        "reason=$reason"
                )

                cause = current.cause
                depth++
            }

            completedFile?.delete()

            NetDiagnostics.write(
                "FILE_DOWNLOAD FAILED"
            )

            null

        } finally {

            temporaryFile?.delete()
            reservation?.close()
        }
    }
}