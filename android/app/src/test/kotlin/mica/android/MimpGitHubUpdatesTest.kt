package mica.android

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MimpGitHubUpdatesTest {
    @get:Rule val folder = TemporaryFolder()

    private val api = "https://api.github.com/repos/Danillchen/Mica/releases/latest"
    private val apk = byteArrayOf(80, 75, 3, 4, 10, 20, 30)
    private val cdn = "https://release-assets.githubusercontent.com/github-production-release-asset/a?ticket=redacted"
    private fun official(tag: String = "v0.2.19") = "https://github.com/Danillchen/Mica/releases/download/$tag/Mimp.apk"
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun quoted(value: String) = buildString { append('"'); append(value); append('"') }

    private fun asset(
        tag: String = "v0.2.19",
        name: String = "Mimp.apk",
        url: String = official(tag),
        size: String = apk.size.toString(),
        checksum: String = quoted("sha256:${digest(apk)}")
    ) = """{"name":"$name","state":"uploaded","size":$size,"browser_download_url":"$url","digest":$checksum}"""

    private fun json(
        tag: String = "v0.2.19",
        draft: Boolean = false,
        prerelease: Boolean = false,
        assets: String = asset(tag)
    ) = """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"assets":[$assets]}"""

    private class Response(
        override val status: Int = 200,
        private val bytes: ByteArray = byteArrayOf(),
        private val headers: Map<String, String> = emptyMap()
    ) : MimpUpdateResponse {
        var opened = false
        var closed = false
        override fun header(name: String): String? = headers[name]
        override fun body(): InputStream {
            opened = true
            return ByteArrayInputStream(bytes)
        }
        override fun close() { closed = true }
    }

    private class Fixture(vararg val responses: Response) {
        val requests = mutableListOf<Pair<String, String>>()
        var clock: () -> Long = { 0 }
        val client = MimpGitHubUpdateClient({ uri: URI, accept: String ->
            responses[requests.size].also { requests += uri.toString() to accept }
        }, { clock() })
    }

    private fun staging() = File(folder.root.canonicalFile, "updates")
    private fun ready(checksum: String? = digest(apk)) = MimpRelease("0.2.19", apk.size.toLong(), "v0.2.19", checksum)

    @Test fun releaseCheckSelectsExactOfficialApkAndComparesVersionNumerically() {
        val response = Response(bytes = json(assets = asset(name = "Mimp-sources.zip") + "," + asset()).toByteArray())
        val fixture = Fixture(response)
        assertEquals(ready(), fixture.client.check("0.2.9"))
        assertEquals(listOf(api to "application/vnd.github+json"), fixture.requests)
        assertTrue(response.closed)
        assertNull(Fixture(Response(bytes = json().toByteArray())).client.check("0.2.19"))
        assertNull(Fixture(Response(bytes = json().toByteArray())).client.check("0.10.0"))
    }

    @Test fun prereleaseDraftAndNonNumericTagsAreNotUpdates() {
        val ignored = listOf(json(draft = true), json(prerelease = true), json(tag = "v0.2.20-rc1"),
            json(tag = "v0.2.020"), json(tag = "main"), json(tag = "v0.3.0+build"))
        for (text in ignored) assertNull(Fixture(Response(bytes = text.toByteArray())).client.check("0.1.0"))
    }

    @Test fun malformedOrAmbiguousAssetMetadataIsRejectedWithoutFallback() {
        val badAssets = listOf(
            asset(name = "Mimp-debug.apk"),
            asset() + "," + asset(),
            asset(url = "https://github.com/Someone/Mica/releases/download/v0.2.19/Mimp.apk"),
            asset(size = "134217729"),
            asset(size = quoted("7")),
            asset(checksum = quoted("sha256:invalid")),
            asset(checksum = quoted("sha512:${digest(apk)}"))
        )
        for (bad in badAssets) {
            assertThrows(MimpUpdateMetadataException::class.java) {
                Fixture(Response(bytes = json(assets = bad).toByteArray())).client.check("0.1.0")
            }
        }
        val absentDigest = json(assets = asset(checksum = "null"))
        assertEquals(ready(null), Fixture(Response(bytes = absentDigest.toByteArray())).client.check("0.1.0"))
    }

    @Test fun checkRejectsRedirectInvalidJsonAndOversizedMetadata() {
        val redirected = Response(status = 302, headers = mapOf("Location" to cdn))
        val declared = Response(headers = mapOf("Content-Length" to "524289"))
        val actual = Response(bytes = ByteArray(524289))
        for (response in listOf(redirected, declared, actual, Response(bytes = (json() + "null").toByteArray()))) {
            val fixture = Fixture(response)
            assertThrows(IOException::class.java) { fixture.client.check("0.1.0") }
            assertEquals(1, fixture.requests.size)
            assertTrue(response.closed)
        }
        assertFalse(redirected.opened)
        assertFalse(declared.opened)
    }

    @Test fun downloadFollowsOnlyOfficialAssetToKnownCdnAndPublishesAtomically() {
        val redirect = Response(302, headers = mapOf("Location" to cdn))
        val result = Response(bytes = apk, headers = mapOf("Content-Length" to apk.size.toString()))
        val fixture = Fixture(redirect, result)
        val progress = mutableListOf<Long>()
        val downloaded = fixture.client.download(ready(), staging(), progress = progress::add)
        assertEquals(listOf(official() to "application/octet-stream", cdn to "application/octet-stream"), fixture.requests)
        assertTrue(downloaded.name.startsWith("Mimp-0.2.19-"))
        assertTrue(downloaded.name.endsWith(".apk"))
        assertArrayEquals(apk, downloaded.readBytes())
        assertEquals(listOf(apk.size.toLong()), progress)
        assertEquals(listOf(downloaded.name), staging().list().orEmpty().toList())
        assertTrue(redirect.closed && result.closed)
    }

    @Test fun unsafeOrRepeatedRedirectIsRejectedBeforeAnotherRequest() {
        val unreachable = listOf(
            "http://release-assets.githubusercontent.com/path",
            "https://release-assets.githubusercontent.com.invalid/path",
            "https://user@release-assets.githubusercontent.com/path",
            "https://release-assets.githubusercontent.com:8443/path",
            "https://github.com/Other/Mica/releases/download/v0.2.19/Mimp.apk",
            official()
        )
        for (candidate in unreachable) {
            val first = Response(302, headers = mapOf("Location" to candidate))
            val fixture = Fixture(first)
            assertThrows(IOException::class.java) { fixture.client.download(ready(), staging()) }
            assertEquals(listOf(official() to "application/octet-stream"), fixture.requests)
            assertTrue(staging().list().orEmpty().isEmpty())
        }
    }

    @Test fun uniqueAllowedRedirectsAreBounded() {
        val hops = Array(5) { index -> Response(302, headers = mapOf("Location" to "$cdn&hop=$index")) }
        val fixture = Fixture(*hops)
        assertThrows(IOException::class.java) { fixture.client.download(ready(), staging()) }
        assertEquals(5, fixture.requests.size)
        assertTrue(hops.all(Response::closed))
        assertTrue(staging().list().orEmpty().isEmpty())
    }

    @Test fun invalidLengthDigestAndZipMagicNeverLeaveAReadyFile() {
        val failures = listOf(
            ready() to Response(bytes = apk.copyOf(apk.size - 1)),
            ready() to Response(bytes = apk + byteArrayOf(0)),
            ready() to Response(bytes = apk, headers = mapOf("Content-Length" to "9")),
            ready() to Response(bytes = apk.copyOf().apply { set(lastIndex, 123) }),
            ready(null) to Response(bytes = ByteArray(apk.size))
        )
        for ((release, response) in failures) {
            assertThrows(MimpUpdateIntegrityException::class.java) { Fixture(response).client.download(release, staging()) }
            assertTrue(response.closed)
            assertTrue(staging().list().orEmpty().isEmpty())
        }
    }

    @Test fun cancellationAndElapsedDeadlineCleanUpTemporaryFiles() {
        var active = true
        val fixture = Fixture(Response(bytes = apk))
        assertThrows(CancellationException::class.java) {
            fixture.client.download(ready(), staging(), isActive = { active }, progress = { active = false })
        }
        assertTrue(staging().list().orEmpty().isEmpty())

        var ticks = 0L
        val slow = Fixture(Response(bytes = apk)).apply { clock = { ticks++ * 60_000_000_000L } }
        assertThrows(IOException::class.java) { slow.client.download(ready(), staging()) }
        assertTrue(staging().list().orEmpty().isEmpty())
    }
}
