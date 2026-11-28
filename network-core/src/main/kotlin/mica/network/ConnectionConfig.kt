package mica.network

import java.net.URI
import java.nio.file.Path
import javax.net.ssl.SSLContext

internal sealed interface Launch {
    data class Local(val port: Int, val truststore: Path) : Launch
    data object Real : Launch

    companion object {
        fun parse(args: Array<String>): Launch? {
            if (args.contentEquals(arrayOf("--real"))) return Real
            if (args.size != 3 || args[0] != "--local") return null
            val port = args[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return runCatching { Local(port, Path.of(args[2])) }.getOrNull()
        }
    }
}

internal class WssTarget private constructor(val uri: URI, val trust: SSLContext) {
    companion object {
        fun local(port: Int, trust: SSLContext): WssTarget {
            require(port in 1..65535)
            return WssTarget(URI("wss://127.0.0.1:$port/mica-network-test"), trust)
        }

        // The allowlist belongs to a reviewed service profile, not command-line input.
        fun real(uri: URI, approved: Set<URI>): WssTarget {
            require(uri in approved && uri.scheme == "wss" && uri.host != null &&
                uri.port in setOf(-1, 443) && uri.rawUserInfo == null && uri.rawFragment == null &&
                uri.rawQuery == null && !uri.rawPath.isNullOrEmpty() && uri.normalize() == uri) {
                "Endpoint is outside the approved WSS profile"
            }
            val standardTrust = SSLContext.getInstance("TLS").apply { init(null, null, null) }
            return WssTarget(uri, standardTrust)
        }
    }
}

/** No profile is activated until the service supplies a permitted endpoint and the matching contract. */
internal object FirstRealLogin {
    private val approvedEndpoints: Set<URI> = emptySet()

    fun target(endpoint: URI): WssTarget = WssTarget.real(endpoint, approvedEndpoints)

    fun blocker(): String =
        "Real mode unavailable: Mica has no approved endpoint and authorization contract."
}
