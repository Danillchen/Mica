package mica.android

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

/** Local staging only. Use [Process] for every updater in the app process. */
internal class MimpUpdatePartFiles {
    private val active = mutableMapOf<File, Lease>()

    class Lease internal constructor(val file: File, private val release: (Lease) -> Unit) : Closeable {
        override fun close() = release(this)
    }

    /** A sweep cannot run between allocating a part file and registering its owner. */
    @Synchronized
    fun create(directory: File): Lease {
        val root = directory.absoluteFile
        if (!root.isDirectory || root.canonicalFile != root) throw IOException("Update staging is unavailable")
        repeat(4) {
            val file = File(root, "mimp-update-${UUID.randomUUID()}.part")
            if (file.createNewFile()) return Lease(file, ::release).also { active[file] = it }
        }
        throw IOException("Cannot create an update staging file")
    }

    @Synchronized
    private fun release(lease: Lease) {
        if (active[lease.file] === lease) active.remove(lease.file)
    }

    /** Reclaim only recognized, inactive partial downloads in the app's dedicated cache directory. */
    @Synchronized
    fun pruneAbandoned(directory: File): Int {
        val root = directory.absoluteFile
        val entries = runCatching {
            if (root.name != "mimp-updates" || !root.isDirectory || root.canonicalFile != root) return 0
            root.listFiles().orEmpty()
        }.getOrElse { return 0 }
        return entries.count { file ->
            if (file in active || !isGeneratedPart(file.name)) false
            else runCatching {
                file.canonicalFile == file.absoluteFile &&
                    Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.delete()
            }.getOrDefault(false)
        }
    }

    companion object {
        val Process = MimpUpdatePartFiles()
        // Android may expose the same trusted application cache through a legitimate parent alias.
        fun directoryIn(cacheDir: File) = File(cacheDir.canonicalFile, "mimp-updates")

        private val uuidPart = Regex("mimp-update-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\\.part")
        private val legacyPart = Regex("mimp-update-(0|[1-9][0-9]{0,19})\\.part")

        private fun isGeneratedPart(name: String): Boolean = uuidPart.matches(name) ||
            legacyPart.matchEntire(name)?.groupValues?.get(1)?.toULongOrNull() != null
    }
}
