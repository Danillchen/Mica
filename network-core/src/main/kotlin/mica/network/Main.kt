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
    if (args.size != 2 || args[0].toIntOrNull() !in 1..65535) {
        println("Usage: mica.network.MainKt <loopback-port> <test-truststore.p12>")
        kotlin.system.exitProcess(2)
    }
    val result = runCatching {
        val wire = LoopbackWss(loopbackTrust(Path.of(args[1])), args[0].toInt())
        val network = Network(wire, ProtocolLog { println(it) })
        QrSession(network).use { session ->
            network.start()
            network.ping().get(2, TimeUnit.SECONDS)
            val state = session.login { println("Local QR display placeholder (synthetic data)") }
            println("Authorization result: $state")
            check(state == AuthState.AUTHORIZED)
            session.logout()
            check(!session.hasSession())
        }
    }
    if (result.isFailure) {
        println("Local integrated client failed")
        kotlin.system.exitProcess(1)
    }
    println("Local integrated client completed")
}
