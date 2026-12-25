
package mica.android

import android.content.Context
import java.io.IOException
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import mica.network.setMaxVersionProvider

internal class AndroidVersionProvider(context: Context) {
    private val cache = context.getSharedPreferences("mica-android-release", Context.MODE_PRIVATE)

    val latestMaxVersion: String
        get() = cache.getString("version", null) ?: INITIAL_MAX_VERSION

    init {
        setMaxVersionProvider {
            latestMaxVersion
        }
    }

    fun check(force: Boolean): String {
        val previous = cache.getString("version", null)
        if (!force && previous != null) return previous
        val version = try {
            fetch()
        } catch (_: IOException) {
            null
        }
        if (version != null) {
            cache.edit().putString("version", version)
                .putString("source", SOURCE)
                .putLong("checkedAt", System.currentTimeMillis()).apply()
        }
        NetDiagnostics.write("ANDROID_RELEASE result=" + when {
            version != null -> "fresh version=$version"
            previous != null -> "cached version=$previous"
            else -> "unavailable"
        })
        return latestMaxVersion
    }

    private fun fetch(): String? {
        val connection = URL(SOURCE).openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4_000
            connection.readTimeout = 4_000
            connection.setRequestProperty("User-Agent", "Mimp-Release-Check")
            if (connection.responseCode != 200) return null
            return connection.inputStream.use { input ->
                val body = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                val deadline = System.nanoTime() + 8_000_000_000L
                while (System.nanoTime() < deadline) {
                    if (Thread.currentThread().isInterrupted) return null
                    val count = input.read(buffer)
                    if (count < 0) return parseAndroidRelease(body.toString("UTF-8"))
                    if (body.size() + count > 1_048_576) return null
                    body.write(buffer, 0, count)
                }
                null
            }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val INITIAL_MAX_VERSION = "26.42.0"
        const val SOURCE = "https://www.rustore.ru/catalog/app/ru.oneme.app"
    }
}

private val releaseMarkup = Regex(
    """<span\b[^>]*\bitemProp\s*=\s*["']softwareVersion["'][^>]*>\s*([0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5})\s*</span\s*>""",
    RegexOption.IGNORE_CASE
)

internal fun parseAndroidRelease(html: String): String? =
    releaseMarkup.findAll(html).map { it.groupValues[1] }.distinct().take(2).toList().singleOrNull()

// Never inherit Android's system HTTP agent, which can include the hardware model and OS build.
internal val MIMP_MEDIA_AGENT: String
    get() = "OKMessages/" + mica.network.MicaApplication.VERSION + " (DESKTOP; Mimp; 1280x720)"
