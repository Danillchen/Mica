package mica.network

import mica.protocol.ProtocolLog
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

fun loopbackTrust(path: Path): SSLContext {
    val keys = KeyStore.getInstance("PKCS12")
    Files.newInputStream(path).use { keys.load(it, "changeit".toCharArray()) }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    trust.init(keys)
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
}

fun main(args: Array<String>) {
    val launch = when (val mode = Launch.parse(args)) {
        null -> {
            println("Usage: mica.network.MainKt --local <loopback-port> <test-truststore.p12> | --real [--confirm-launch]")
            kotlin.system.exitProcess(2)
        }
        is Launch.Real -> mode
        is Launch.Local -> mode
    }
    if (launch is Launch.Real && !launch.launchConfirmed) {
        println("No connection attempted. Use --real --confirm-launch only when ready for one trial.")
        kotlin.system.exitProcess(3)
    }
    if (launch is Launch.Real && GraphicsEnvironment.isHeadless()) {
        println("No connection attempted. QR authorization requires a graphical desktop.")
        kotlin.system.exitProcess(3)
    }
    val log = ProtocolLog { println(it) }
    val result = runCatching {
        val network = when (launch) {
            is Launch.Local -> Network(LoopbackWss(loopbackTrust(launch.truststore), launch.port), log)
            is Launch.Real -> {
                println(FirstRealLogin.permissionNotice)
                Network(JdkWss(FirstRealLogin.target(FirstRealLogin.endpoint, launch.launchConfirmed), 10_000),
                    log, MaxWebContract())
            }
        }
        QrSession(network, if (launch is Launch.Real) 60_000 else 5000).use { session ->
            val runtime = Runtime.getRuntime()
            val cancel = Thread({ session.close() }, "mica-console-cancel")
            runtime.addShutdownHook(cancel)
            try {
                try {
                    network.start()
                } catch (error: NetworkFailure) {
                    if (network.transportEstablished) println("TLS and WSS established; application session failed.")
                    else if (error.problem == NetworkProblem.WEBSOCKET) println("TLS established; WebSocket upgrade rejected.")
                    println("Connection result: ${error.problem}")
                    throw error
                }
                println("TLS and WSS established; application session opened.")
                if (launch is Launch.Local) network.ping().get(2, TimeUnit.SECONDS)
                val state = QrWindow().use { qr -> session.login {
                    println("QR received.")
                    qr.show(it, session::cancel)
                } }
                println("Authorization result: $state")
                network.failure?.let { println("Connection result: $it") }
                if (state == AuthState.AUTHORIZED) session.logout()
                else check(state == AuthState.CANCELLED)
                check(!session.hasSession())
            } finally {
                runCatching { runtime.removeShutdownHook(cancel) }
            }
        }
    }
    if (result.isFailure) {
        println("Trial stopped.")
        kotlin.system.exitProcess(1)
    }
    println(if (launch is Launch.Local) "Local integrated client completed" else "Trial finished; connection closed.")
}
