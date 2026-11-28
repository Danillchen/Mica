package mica.ws

import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

object TestTrust {
    private fun load(path: Path, password: CharArray) = KeyStore.getInstance("PKCS12").apply {
        Files.newInputStream(path).use { load(it, password) }
    }

    fun client(path: Path): SSLContext {
        val password = "changeit".toCharArray()
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(load(path, password))
        return SSLContext.getInstance("TLS").apply { init(null, factory.trustManagers, null) }
    }

    fun server(path: Path): SSLContext {
        val password = "changeit".toCharArray()
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(load(path, password), password)
        return SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) }
    }
}
