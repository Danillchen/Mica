package mica.ws

import java.nio.file.Path
import java.util.concurrent.TimeUnit

fun main(args: Array<String>) {
    if (args.size != 2) {
        println("Usage: MainKt <loopback-port> <test-truststore.p12>")
        kotlin.system.exitProcess(2)
    }
    val result = runCatching {
        Session(Client(TestTrust.client(Path.of(args[1])), args[0].toInt(), log = { println(it) })).use {
            it.start().get(5, TimeUnit.SECONDS)
            it.ping().get(5, TimeUnit.SECONDS)
            it.beginQr { println("Synthetic QR display placeholder") }
            check(!it.checkConfirmation())
            check(it.checkConfirmation())
            it.chats().get(5, TimeUnit.SECONDS)
            it.history().get(5, TimeUnit.SECONDS)
            it.send("synthetic message").get(5, TimeUnit.SECONDS)
            check(it.event(1_000) != null)
            it.end()
        }
    }
    if (result.isFailure) {
        println("Local WebSocket demo failed")
        kotlin.system.exitProcess(1)
    }
    println("Local WebSocket demo completed")
}
