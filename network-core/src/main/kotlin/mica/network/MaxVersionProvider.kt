package mica.network

import java.io.InputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.Properties
import java.util.zip.GZIPInputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

internal class MaxVersionProvider(
    private val cache: Path,
    private val open: (URI) -> InputStream = ::readIndex
) {
    data class Release(val version: String, val source: URI)
    data class Observation(val release: Release, val checkedAt: Instant,
                           val fromCache: Boolean, val cacheStored: Boolean)

    // Preserve the existing fresh-only API for diagnostics and tests.
    fun check(): Release? = refresh(allowCached = false)?.release

    fun refresh(allowCached: Boolean = true): Observation? {
        val release = runCatching { desktopDeb() }.getOrNull()
            ?: runCatching { desktopRpm() }.getOrNull()
        if (release == null) return if (allowCached) readCache() else null
        val checkedAt = Instant.now()
        val stored = runCatching { save(release, checkedAt) }.isSuccess
        return Observation(release, checkedAt, fromCache = false, cacheStored = stored)
    }

    private fun readCache(): Observation? = runCatching {
        val data = Properties().apply {
            Files.newInputStream(cache).use { input ->
                val bytes = input.readNBytes(16 * 1024 + 1)
                require(bytes.size <= 16 * 1024)
                load(bytes.inputStream())
            }
        }
        require(data.getProperty("platform") == "DESKTOP")
        val version = data.getProperty("observedVersion")
        require(RELEASE_VERSION.matches(version))
        val source = URI.create(data.getProperty("source"))
        val relative = RPM_BASE.relativize(source)
        require(source == DEB || (RPM_PRIMARY.matches(relative.toString()) && RPM_BASE.resolve(relative) == source))
        val checkedAt = Instant.parse(data.getProperty("checkedAt"))
        require(!checkedAt.isAfter(Instant.now()))
        Observation(Release(version, source), checkedAt, fromCache = true, cacheStored = true)
    }.getOrNull()

    private fun save(observed: Release, checkedAt: Instant) {
        val data = Properties().apply {
            setProperty("platform", "DESKTOP")
            setProperty("observedVersion", observed.version)
            setProperty("source", observed.source.toString())
            setProperty("checkedAt", checkedAt.toString())
            MaxClientCompatibility.desktopPhoneVersion()?.let {
                setProperty("confirmedMicaVersion", it.appVersion)
                setProperty("confirmedMicaBuildNumber", it.buildNumber.toString())
            }
        }
        val directory = cache.toAbsolutePath().parent
        Files.createDirectories(directory)
        val temporary = Files.createTempFile(directory, "max-release-", ".tmp")
        try {
            Files.newOutputStream(temporary).use { data.store(it, null) }
            Files.move(temporary, cache, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun desktopDeb(): Release? {
        val text = open(DEB).use { bounded(it).toString(Charsets.UTF_8) }
        val versions = text.split(Regex("\r?\n\r?\n")).mapNotNull { paragraph ->
            val fields = paragraph.lineSequence().filter { it.firstOrNull()?.isWhitespace() == false }
                .mapNotNull { line ->
                    val colon = line.indexOf(':')
                    if (colon < 1) null else line.substring(0, colon) to line.substring(colon + 1).trim()
                }.toMap()
            if (fields["Package"] == "max" && fields["Architecture"] == "amd64") fields["Version"] else null
        }
        return latest(versions)?.let { Release(it, DEB) }
    }

    private fun desktopRpm(): Release? {
        val metadata = open(RPM_INDEX).use { xml(bounded(it)) }
        val primary = elements(metadata, "data").firstOrNull { it.getAttribute("type") == "primary" } ?: return null
        val location = primary.getElementsByTagName("location").item(0) as? Element ?: return null
        val path = location.getAttribute("href")
        if (!RPM_PRIMARY.matches(path)) return null
        val source = RPM_BASE.resolve(path)
        val packages = open(source).use { input -> GZIPInputStream(input).use { xml(bounded(it)) } }
        val versions = elements(packages, "package").mapNotNull { pkg ->
            val name = pkg.getElementsByTagName("name").item(0)?.textContent
            val arch = pkg.getElementsByTagName("arch").item(0)?.textContent
            val version = pkg.getElementsByTagName("version").item(0) as? Element
            if (name == "max" && arch == "x86_64") version?.getAttribute("ver") else null
        }
        return latest(versions)?.let { Release(it, source) }
    }

    companion object {
        private const val LIMIT = 1024 * 1024
        private val DEB = URI("https://download.max.ru/linux/deb/dists/stable/main/binary-amd64/Packages")
        private val RPM_BASE = URI("https://download.max.ru/linux/rpm/el/9/x86_64/")
        private val RPM_INDEX = RPM_BASE.resolve("repodata/repomd.xml")
        private val RPM_PRIMARY = Regex("repodata/[a-f0-9]{64}-primary\\.xml\\.gz")
        private val RELEASE_VERSION = Regex("[0-9]{1,5}(?:\\.[0-9]{1,5}){2}")
        const val FUTURE_ANDROID_SOURCE = "https://www.rustore.ru/catalog/app/ru.oneme.app"

        fun installed() = MaxVersionProvider(Path.of(System.getProperty("user.home"), ".mica", "max-desktop-release.properties"))

        private fun latest(versions: List<String>): String? =
            versions.filter(RELEASE_VERSION::matches).maxByOrNull { version ->
                version.split('.').fold(0L) { total, part -> total * 100_000 + part.toInt() }
            }

        private fun bounded(input: InputStream): ByteArray = input.readNBytes(LIMIT + 1).also {
            if (it.size > LIMIT) throw IOException("Release index too large")
        }

        private fun readIndex(uri: URI): InputStream {
            val connection = uri.toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                if (connection.responseCode != 200) throw IOException("Release index unavailable")
                return bounded(connection.inputStream).inputStream()
            } finally {
                connection.disconnect()
            }
        }

        private fun xml(bytes: ByteArray) = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
            setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        }.newDocumentBuilder().parse(bytes.inputStream())

        private fun elements(document: org.w3c.dom.Document, tag: String): List<Element> {
            val nodes = document.getElementsByTagName(tag)
            return (0 until nodes.length).map { nodes.item(it) as Element }
        }
    }
}
