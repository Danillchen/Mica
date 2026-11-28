package mica.network

import mica.protocol.ProtocolLog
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
            println("Usage: mica.network.MainKt --local <loopback-port> <test-truststore.p12> | --real")
            kotlin.system.exitProcess(2)
        }
        Launch.Real -> {
            println(FirstRealLogin.blocker())
            kotlin.system.exitProcess(3)
        }
        is Launch.Local -> mode
    }
    val result = runCatching {
        val wire = LoopbackWss(loopbackTrust(launch.truststore), launch.port)
        val network = Network(wire, ProtocolLog { println(it) })
        QrSession(network).use { session ->
            val runtime = Runtime.getRuntime()
            val cancel = Thread({ session.close() }, "mica-console-cancel")
            runtime.addShutdownHook(cancel)
            try {
                network.start()
                network.ping().get(2, TimeUnit.SECONDS)
                val state = QrWindow().use { qr -> session.login { qr.show(it, session::cancel) } }
                println("Authorization result: $state")
                if (state == AuthState.AUTHORIZED) session.logout()
                else check(state == AuthState.CANCELLED)
                check(!session.hasSession())
            } finally {
                runCatching { runtime.removeShutdownHook(cancel) }
            }
        }
    }
    if (result.isFailure) {
        println("Local integrated client failed")
        kotlin.system.exitProcess(1)
    }
    println("Local integrated client completed")
}
