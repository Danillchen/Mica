package mica.network

import java.net.URI
import java.nio.file.Path
import javax.net.ssl.SSLContext

internal sealed interface Launch {
    data class Local(val port: Int, val truststore: Path) : Launch
    data class Real(val launchConfirmed: Boolean) : Launch
    data class Mobile(val launchConfirmed: Boolean, val kolibri: Boolean = false) : Launch

    companion object {
        fun parse(args: Array<String>): Launch? {
            if (args.contentEquals(arrayOf("--real"))) return Real(launchConfirmed = false)
            if (args.contentEquals(arrayOf("--real", "--confirm-launch"))) return Real(launchConfirmed = true)
            if (args.contentEquals(arrayOf("--mobile"))) return Mobile(launchConfirmed = false)
            if (args.contentEquals(arrayOf("--mobile", "--confirm-launch"))) return Mobile(launchConfirmed = true)
            if (args.contentEquals(arrayOf("--mobile", "--kolibri", "--confirm-launch"))) return Mobile(true, true)
            if (args.size != 3 || args[0] != "--local") return null
            val port = args[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return runCatching { Local(port, Path.of(args[2])) }.getOrNull()
        }
    }
}

internal class WssTarget private constructor(val uri: URI, val trust: SSLContext, val userAgent: String?) {
    companion object {
        fun local(port: Int, trust: SSLContext): WssTarget {
            require(port in 1..65535)
            return WssTarget(URI("wss://127.0.0.1:$port/mica-network-test"), trust, null)
        }

        // The allowlist belongs to a reviewed service profile, not command-line input.
        fun real(uri: URI, allowed: Set<URI>): WssTarget {
            require(uri in allowed && uri.scheme == "wss" && uri.host != null &&
                uri.port in setOf(-1, 443) && uri.rawUserInfo == null && uri.rawFragment == null &&
                uri.rawQuery == null && !uri.rawPath.isNullOrEmpty() && uri.normalize() == uri) {
                "Endpoint is outside the approved WSS profile"
            }
            val standardTrust = SSLContext.getInstance("TLS").apply { init(null, null, null) }
            return WssTarget(uri, standardTrust, MicaApplication.NAME)
        }
    }
}

internal object FirstRealLogin {
    val endpoint: URI = URI("wss://api.oneme.ru/websocket")
    private val allowedEndpoints = setOf(endpoint)

    fun target(endpoint: URI, launchConfirmed: Boolean): WssTarget {
        require(launchConfirmed) { "Real mode requires explicit confirmation for this launch." }
        return WssTarget.real(endpoint, allowedEndpoints)
    }

    const val permissionNotice = "Direct access permission from MAX has not been confirmed."
}

