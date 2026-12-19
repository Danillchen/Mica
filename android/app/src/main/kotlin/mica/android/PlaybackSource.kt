package mica.android

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaPlayer
import java.io.*
import java.net.*
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import mica.network.MicaApplication

/** One source per playback. Signed URLs never leave the app or reach the platform player. */
internal class PlaybackSource(
    private val context: Context,
    private val originalTicket: PlaybackOriginalMemory.Ticket? = null
) : Closeable {
    private class Response(val connection: HttpsURLConnection, val length: Long, val seekable: Boolean) : Closeable {
        val input = DataInputStream(connection.inputStream)
        override fun close() {
            runCatching { input.close() }
            connection.disconnect()
        }
    }

    @Volatile private var stopped = false
    @Volatile private var video: Video? = null
    private fun checkOpen() {
        if (stopped) throw InterruptedIOException("Playback stopped")
    }

    private fun connect(link: String, audio: Boolean, start: Long = 0): Response {
        var url = link
        for (hop in 0..3) {
            checkOpen()
            require(ChatMedia.allowed(url, audio))
            val uri = URI(url)
            val addresses = InetAddress.getAllByName(uri.host)
            check(addresses.isNotEmpty() && addresses.all(::isPublicMediaAddress))
            val connection = uri.toURL().openConnection(Proxy.NO_PROXY) as HttpsURLConnection
            var handedOff = false
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = 9000
                connection.readTimeout = 12000
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Accept", "*/*")
                if (!audio) {
                    // The video CDN requires a media agent matching the DESKTOP session.
                    connection.setRequestProperty("User-Agent",
                        "OKMessages/" + MicaApplication.VERSION + " (DESKTOP; " + MicaApplication.NAME + "; 1280x720)")
                    connection.setRequestProperty("Range", "bytes=$start-")
                }
                val status = connection.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    url = uri.resolve(checkNotNull(connection.getHeaderField("Location"))).toString()
                    continue
                }
                if (status in 500..599 || status == 408) throw IOException("Media server unavailable")
                check(status == 200 && start == 0L || status == 206) { "Media HTTP $status" }
                val length = connection.contentLengthLong
                val size = if (status == 206) {
                    checkNotNull(rangeSize(connection.getHeaderField("Content-Range"), start, length))
                } else length
                check(size <= LIMIT && size != 0L) { "Media size" }
                checkOpen()
                // Some CDNs return 200 for bytes=0- even though a nonzero offset yields 206.
                val seekable = status == 206 || (size > 0 &&
                    !connection.getHeaderField("Accept-Ranges").equals("none", ignoreCase = true))
                val response = Response(connection, size, seekable)
                handedOff = true
                return response
            } finally { if (!handedOff) connection.disconnect() }
        }
        error("Too many redirects")
    }

    suspend fun prepare(
        player: MediaPlayer, audio: Boolean, resolve: suspend () -> String, progress: (Int) -> Unit
    ): Unit = withContext(Dispatchers.IO) {
        var link = resolve()
        val first = try {
            connect(link, audio)
        } catch (failure: IOException) {
            ensureActive()
            checkOpen()
            // A fresh ticket can point at a different CDN server after a timeout.
            delay(250)
            link = resolve()
            connect(link, audio)
        }
        var capture: PlaybackOriginalMemory.Capture? = null
        try {
            if (!audio && first.seekable) {
                val stream = Video(link, first)
                video = stream
                ensureActive()
                checkOpen()
                player.setDataSource(stream)
            } else {
                first.use {
                    capture = originalTicket?.let { ticket -> CompletedPlaybackOriginals.begin(ticket, it.length) }
                    download(it, player, progress, capture)
                }
            }
            ensureActive()
            player.prepare()
            if (!stopped && isActive) capture?.let(CompletedPlaybackOriginals::prepared)
        } finally {
            capture?.let(CompletedPlaybackOriginals::cancel)
        }
    }

    // Voice clips and servers without byte ranges use an anonymous temporary file.
    private suspend fun download(
        response: Response, player: MediaPlayer, progress: (Int) -> Unit,
        capture: PlaybackOriginalMemory.Capture?
    ) {
        val length = response.length
        val limit = minOf(LIMIT, context.cacheDir.usableSpace - 32L * 1024 * 1024)
        check(length <= limit && limit > 0) { "Media size" }
        val file = File.createTempFile("mimp-play-", ".part", context.cacheDir)
        try {
            RandomAccessFile(file, "rw").use { local ->
                check(file.delete())
                var loaded = 0L
                var percent = -1
                val deadline = android.os.SystemClock.elapsedRealtime() + 180_000
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    checkOpen()
                    check(android.os.SystemClock.elapsedRealtime() < deadline)
                    val n = response.input.read(buffer)
                    if (n < 0) break
                    loaded += n
                    check(loaded <= limit) { "Media size" }
                    local.write(buffer, 0, n)
                    if (capture != null) CompletedPlaybackOriginals.append(capture, buffer, n)
                    if (length > 0) {
                        val next = (loaded * 100 / length).toInt().coerceAtMost(100)
                        if (next != percent) { progress(next); percent = next }
                    }
                }
                check(loaded > 0 && (length < 0 || loaded == length))
                currentCoroutineContext().ensureActive()
                local.seek(0)
                player.setDataSource(local.fd)
            }
        } finally { file.delete() }
    }

    /** Read sequentially over one connection. Reopen a validated range only for an uncached seek. */
    private inner class Video(private val link: String, first: Response) : MediaDataSource() {
        private val length = first.length
        private var response: Response? = first
        private var cursor = 0L
        private val cache = VideoBlocks(length) { start, bytes ->
            for (attempt in 0..1) {
                checkOpen()
                try {
                    if (cursor != start || response == null) {
                        response?.close()
                        response = connect(link, false, start)
                    }
                    val part = checkNotNull(response)
                    if (part.length != length) throw IOException("Video changed")
                    part.input.readFully(bytes)
                    cursor = start + bytes.size
                    if (cursor == length) { part.close(); response = null }
                    break
                } catch (failure: IOException) {
                    response?.close()
                    response = null
                    if (attempt == 1) throw failure
                } catch (failure: Exception) {
                    throw IOException("Invalid media response", failure)
                }
            }
        }

        override fun getSize() = length
        @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            checkOpen()
            return cache.read(position, buffer, offset, size)
        }

        @Synchronized override fun close() {
            stopped = true
            response?.close()
            response = null
            cache.clear()
        }
    }

    fun cancel() { stopped = true }

    override fun close() {
        cancel()
        video?.close()
        video = null
    }

    companion object {
        const val LIMIT = 192L * 1024 * 1024
        private val range = Regex("""bytes (\d{1,12})-(\d{1,12})/(\d{1,12})""")

        fun rangeSize(header: String?, offset: Long, received: Long): Long? {
            val fields = range.matchEntire(header ?: return null)?.groupValues ?: return null
            val total = fields[3].toLong()
            if (fields[1].toLong() != offset || fields[2].toLong() + 1 != total || total <= offset) return null
            return total.takeIf { received == -1L || total - offset == received }
        }
    }
}
