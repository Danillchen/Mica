package mica.android

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CancellationException
import javax.net.ssl.HttpsURLConnection

internal data class MimpRelease(val version: String, val size: Long, val tag: String, val sha256: String?)

internal class MimpUpdateMetadataException(message: String, cause: Throwable? = null) : IOException(message, cause)
internal class MimpUpdateIntegrityException(message: String) : IOException(message)

/** Blocking; call from the updater's IO context. Installation and package signing checks are separate. */
internal object MimpGitHubUpdates {
    private val client = MimpGitHubUpdateClient(::openGitHubUpdateResponse)

    fun check(currentVersion: String): MimpRelease? = client.check(currentVersion)

    fun pruneAbandonedPartFiles(directory: File): Int = MimpUpdatePartFiles.Process.pruneAbandoned(directory)

    fun download(
        release: MimpRelease,
        directory: File,
        isActive: () -> Boolean = { true },
        progress: (Long) -> Unit = {}
    ): File = client.download(release, directory, isActive, progress)
}

internal interface MimpUpdateResponse : Closeable {
    val status: Int
    fun header(name: String): String?
    fun body(): InputStream
}

/** The transport is replaceable for offline tests; URLs are always derived and checked here. */
internal class MimpGitHubUpdateClient(
    private val open: (URI, String) -> MimpUpdateResponse,
    private val nanoTime: () -> Long = System::nanoTime
) {
    fun check(currentVersion: String): MimpRelease? {
        val installed = parseVersion(currentVersion) ?: throw MimpUpdateMetadataException("Unrecognized installed version")
        val started = nanoTime()
        fun verify() = checkRunning(started, CHECK_TIMEOUT_MS) { true }

        verify()
        return open(API_URL, "application/vnd.github+json").use { response ->
            verify()
            if (response.status != 200) throw IOException("GitHub release check: HTTP ${response.status}")
            requireIdentity(response) { MimpUpdateMetadataException(it) }
            val length = declaredLength(response) { MimpUpdateMetadataException(it) }
            if (length != null && length !in 1..MAX_JSON_BYTES.toLong()) throw MimpUpdateMetadataException("Release metadata size")
            val bytes = response.body().use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    verify()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count > MAX_JSON_BYTES - out.size()) throw MimpUpdateMetadataException("Release metadata size")
                    out.write(buffer, 0, count)
                }
                out.toByteArray()
            }
            verify()
            if (length != null && bytes.size.toLong() != length) throw MimpUpdateMetadataException("Incomplete release metadata")
            val text = try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (error: java.nio.charset.CharacterCodingException) {
                throw MimpUpdateMetadataException("Invalid release metadata encoding", error)
            }
            releaseFrom(parseJson(text), installed)
        }
    }

    fun download(
        release: MimpRelease,
        directory: File,
        isActive: () -> Boolean = { true },
        progress: (Long) -> Unit = {}
    ): File {
        val version = parseVersion(release.tag) ?: throw MimpUpdateMetadataException("Invalid release version")
        if (version.toString() != release.version || release.size !in MIN_APK_BYTES..MAX_APK_BYTES) {
            throw MimpUpdateMetadataException("Invalid release metadata")
        }
        val expectedDigest = release.sha256?.let(::parseDigestHex)
        val start = releaseUrl(release.tag)
        val started = nanoTime()
        fun verify() = checkRunning(started, DOWNLOAD_TIMEOUT_MS, isActive)

        verify()
        val staging = directory.absoluteFile
        if (staging.canonicalFile != staging || (!staging.isDirectory && !staging.mkdir()) || !staging.isDirectory) {
            throw IOException("Update staging is unavailable")
        }
        val installedName = File(staging, "Mimp-${release.version}-${UUID.randomUUID()}.apk")
        val part = MimpUpdatePartFiles.Process.create(staging)
        val temporary = part.file
        var moved = false
        var complete = false
        try {
            readAsset(start, ::verify) { response ->
                requireIdentity(response, ::MimpUpdateIntegrityException)
                val length = declaredLength(response, ::MimpUpdateIntegrityException)
                if (length != null && length != release.size) throw MimpUpdateIntegrityException("APK length mismatch")
                val hash = expectedDigest?.let { MessageDigest.getInstance("SHA-256") }
                var copied = 0L
                var lastProgress = 0L
                FileOutputStream(temporary).use { output ->
                    response.body().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            verify()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count > release.size - copied) throw MimpUpdateIntegrityException("APK exceeds declared size")
                            output.write(buffer, 0, count)
                            hash?.update(buffer, 0, count)
                            copied += count
                            if (copied == release.size || copied - lastProgress >= 256 * 1024L) {
                                progress(copied)
                                lastProgress = copied
                            }
                        }
                    }
                    verify()
                    if (copied != release.size) throw MimpUpdateIntegrityException("Incomplete APK")
                    if (hash != null && !MessageDigest.isEqual(expectedDigest, hash.digest())) {
                        throw MimpUpdateIntegrityException("APK does not match GitHub's SHA-256 digest")
                    }
                    output.fd.sync()
                }
            }
            verify()
            DataInputStream(temporary.inputStream()).use {
                if (it.readInt() != APK_HEADER) throw MimpUpdateIntegrityException("Downloaded file is not an APK")
            }
            Files.move(temporary.toPath(), installedName.toPath(), ATOMIC_MOVE)
            moved = true
            verify()
            complete = true
            return installedName
        } finally {
            try {
                if (!complete) {
                    temporary.delete()
                    if (moved) installedName.delete()
                }
            } finally {
                part.close()
            }
        }
    }

    private fun readAsset(start: URI, verify: () -> Unit, consume: (MimpUpdateResponse) -> Unit) {
        var url = start
        val visited = mutableSetOf<URI>()
        repeat(MAX_REDIRECTS + 1) { hop ->
            verify()
            if (!validAssetUrl(url, start) || !visited.add(url)) throw MimpUpdateIntegrityException("Untrusted update redirect")
            url = open(url, "application/octet-stream").use { response ->
                verify()
                when (response.status) {
                    200 -> { consume(response); return }
                    301, 302, 303, 307, 308 -> {
                        if (hop == MAX_REDIRECTS) throw MimpUpdateIntegrityException("Too many update redirects")
                        val location = response.header("Location") ?: throw MimpUpdateIntegrityException("Update redirect without target")
                        if (location.length > MAX_LOCATION_LENGTH) throw MimpUpdateIntegrityException("Update redirect is too long")
                        try { url.resolve(location) } catch (_: IllegalArgumentException) {
                            throw MimpUpdateIntegrityException("Invalid update redirect")
                        }
                    }
                    else -> throw IOException("GitHub APK download: HTTP ${response.status}")
                }
            }
        }
        throw MimpUpdateIntegrityException("Incomplete update redirect")
    }

    private fun checkRunning(started: Long, timeoutMs: Long, isActive: () -> Boolean) {
        if (Thread.currentThread().isInterrupted || !isActive()) throw CancellationException("Update cancelled")
        if (nanoTime() - started > timeoutMs * 1_000_000L) throw IOException("GitHub update timed out")
    }
}

private data class StableVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<StableVersion> {
    override fun compareTo(other: StableVersion): Int =
        compareValuesBy(this, other, StableVersion::major, StableVersion::minor, StableVersion::patch)
    override fun toString(): String = "$major.$minor.$patch"
}

private const val REPO = "Danillchen/Mica"
private const val ASSET_NAME = "Mimp.apk"
private const val APK_HEADER = 0x504b0304
private const val MIN_APK_BYTES = 4L
private const val MAX_APK_BYTES = 128L * 1024 * 1024
private const val MAX_JSON_BYTES = 512 * 1024
private const val MAX_LOCATION_LENGTH = 16_384
private const val MAX_REDIRECTS = 4
private const val CHECK_TIMEOUT_MS = 30_000L
private const val DOWNLOAD_TIMEOUT_MS = 240_000L
private val API_URL = URI("https://api.github.com/repos/$REPO/releases/latest")
private val cdnHosts = setOf(
    "release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com"
)
private const val VERSION_PART = "(0|[1-9][0-9]{0,8})"
private val stableTag = Regex("v?$VERSION_PART\\.$VERSION_PART\\.$VERSION_PART")
private val byteCount = Regex("[0-9]{1,10}")
private val digestHex = Regex("[0-9a-f]{64}")

private fun parseVersion(value: String): StableVersion? = stableTag.matchEntire(value)?.destructured?.let { parts ->
    val (major, minor, patch) = parts
    StableVersion(major.toInt(), minor.toInt(), patch.toInt())
}

private fun releaseUrl(tag: String): URI = URI("https://github.com/$REPO/releases/download/$tag/$ASSET_NAME")

private fun validAssetUrl(candidate: URI, original: URI): Boolean {
    if (candidate == original) return true
    if (candidate.scheme != "https" || candidate.isOpaque || candidate.rawUserInfo != null ||
        candidate.rawFragment != null || candidate.port !in setOf(-1, 443) ||
        candidate.rawPath.isNullOrEmpty()
    ) return false
    return candidate.host?.lowercase() in cdnHosts
}

private fun declaredLength(response: MimpUpdateResponse, invalid: (String) -> IOException): Long? =
    response.header("Content-Length")?.let { raw ->
        if (!byteCount.matches(raw)) throw invalid("Invalid response length")
        raw.toLong()
    }

private fun requireIdentity(response: MimpUpdateResponse, invalid: (String) -> IOException) {
    val encoding = response.header("Content-Encoding")
    if (encoding != null && !encoding.equals("identity", ignoreCase = true)) throw invalid("Unexpected update encoding")
}

private fun parseJson(text: String): JsonObject {
    try {
        return JsonReader(StringReader(text)).use { reader ->
            reader.strictness = Strictness.STRICT
            val result = JsonParser.parseReader(reader)
            if (!result.isJsonObject || reader.peek() != JsonToken.END_DOCUMENT) throw MimpUpdateMetadataException("Invalid release metadata")
            result.asJsonObject
        }
    } catch (error: JsonParseException) {
        throw MimpUpdateMetadataException("Invalid release metadata", error)
    } catch (error: IOException) {
        if (error is MimpUpdateMetadataException) throw error
        throw MimpUpdateMetadataException("Invalid release metadata", error)
    }
}

private fun JsonElement?.strictString(): String? =
    this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

private fun JsonElement?.strictBoolean(): Boolean? =
    this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

private fun releaseFrom(root: JsonObject, installed: StableVersion): MimpRelease? {
    val draft = root.get("draft").strictBoolean() ?: throw MimpUpdateMetadataException("Missing release status")
    val prerelease = root.get("prerelease").strictBoolean() ?: throw MimpUpdateMetadataException("Missing release status")
    if (draft || prerelease) return null
    val tag = root.get("tag_name").strictString() ?: throw MimpUpdateMetadataException("Missing release tag")
    val version = parseVersion(tag) ?: return null
    if (version <= installed) return null

    val assets = root.get("assets")?.takeIf { it.isJsonArray }?.asJsonArray ?: throw MimpUpdateMetadataException("Missing release assets")
    val match = assets.mapNotNull { it.takeIf(JsonElement::isJsonObject)?.asJsonObject }
        .filter { it.get("name").strictString() == ASSET_NAME }.singleOrNull() ?: throw MimpUpdateMetadataException("Release APK unavailable")
    val state = match.get("state")
    if (state != null && state.strictString() != "uploaded") throw MimpUpdateMetadataException("Release APK unavailable")
    if (match.get("browser_download_url").strictString() != releaseUrl(tag).toString()) {
        throw MimpUpdateMetadataException("Release APK URL does not match the official repository")
    }
    val rawSize = match.get("size")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString
    val size = rawSize?.takeIf(byteCount::matches)?.toLong()
        ?.takeIf { it in MIN_APK_BYTES..MAX_APK_BYTES } ?: throw MimpUpdateMetadataException("Invalid release APK size")
    val checksum = match.get("digest")?.takeUnless { it.isJsonNull }?.let {
        val raw = it.strictString()?.takeIf { value -> value.startsWith("sha256:") }
            ?: throw MimpUpdateMetadataException("Invalid GitHub APK digest")
        raw.substring("sha256:".length).lowercase().takeIf(digestHex::matches)
            ?: throw MimpUpdateMetadataException("Invalid GitHub APK digest")
    }
    return MimpRelease(version.toString(), size, tag, checksum)
}

private fun parseDigestHex(value: String): ByteArray {
    if (!digestHex.matches(value)) throw MimpUpdateMetadataException("Invalid release digest")
    return ByteArray(32) { index -> value.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}

private fun openGitHubUpdateResponse(uri: URI, accept: String): MimpUpdateResponse {
    val connection = uri.toURL().openConnection() as HttpsURLConnection
    connection.instanceFollowRedirects = false
    connection.useCaches = false
    connection.connectTimeout = 12_000
    connection.readTimeout = 20_000
    connection.setRequestProperty("User-Agent", "Mimp-Android-Updater")
    connection.setRequestProperty("Accept-Encoding", "identity")
    connection.setRequestProperty("Accept", accept)
    if (uri == API_URL) connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
    return object : MimpUpdateResponse {
        override val status: Int by lazy { connection.responseCode }
        override fun header(name: String): String? = connection.getHeaderField(name)
        override fun body(): InputStream = connection.inputStream
        override fun close() = connection.disconnect()
    }
}
