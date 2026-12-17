package mica.android

import android.content.Context
import androidx.core.content.FileProvider
import java.io.File

/** Temporary unpublished audio. The view model owns it until send, removal or logout. */
internal class VoiceDraft(val file: File, val duration: Long, val wave: ByteArray) {
    init { require(duration in 1L..MAX_MS && wave.size == 80) }

    fun attachment(context: Context): OutgoingAttachment {
        check(file.isFile && file.canonicalFile.parentFile == directory(context).canonicalFile)
        return OutgoingAttachment(
            uri = FileProvider.getUriForFile(context, context.packageName + ".attachments", file),
            type = OutgoingAttachmentType.Voice,
            name = "voice.ogg", mimeType = "audio/ogg", size = file.length(), recording = this
        )
    }

    fun discard() { file.delete() }

    companion object {
        const val MAX_MS = 600_000L
        fun directory(context: Context) = File(context.cacheDir,"mimp-voice")
        private val started = java.util.concurrent.atomic.AtomicBoolean()

        fun clearAbandoned(context: Context) {
            if (!started.compareAndSet(false, true)) return
            directory(context).listFiles()?.forEach {
                if (it.name.startsWith("clip-") && it.name.endsWith(".ogg")) it.delete()
            }
        }

        fun newFile(context: Context): File {
            val dir = directory(context)
            check(dir.isDirectory || dir.mkdirs())
            return File.createTempFile("clip-", ".ogg", dir)
        }

        fun envelope(samples: List<Int>): ByteArray {
            if (samples.isEmpty()) return ByteArray(80)
            val max = (samples.maxOrNull() ?: 0).coerceAtLeast(1000)
            return ByteArray(80) { i ->
                val first = i * samples.size / 80
                val end = maxOf(first + 1, (i + 1) * samples.size / 80)
                var peak = 0
                for (p in first until end) peak = maxOf(peak, samples[p])
                (127.0 * kotlin.math.sqrt(peak.toDouble() / max)).toInt().coerceIn(0,127).toByte()
            }
        }
    }
}
