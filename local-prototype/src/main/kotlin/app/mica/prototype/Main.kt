package app.mica.prototype

import app.mica.prototype.connection.ConnectionManager
import app.mica.prototype.diagnostics.OperationLog
import app.mica.prototype.session.TestSession
import app.mica.prototype.transport.TestTls
import java.nio.file.Path
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.size != 2 || args[0].toIntOrNull() !in 1..65535) {
        println("Usage: MainKt <loopback-port> <test-truststore.p12>")
        exitProcess(2)
    }
    val completed = runCatching {
        val context = TestTls.client(Path.of(args[1]), "changeit".toCharArray())
        TestSession(ConnectionManager(context, args[0].toInt(), log = OperationLog.console)).use { session ->
            session.start().get(8, SECONDS)
            session.chats().get(3, SECONDS)
            session.history().get(3, SECONDS)
            session.send("synthetic demo").get(3, SECONDS)
            check(session.nextMessage(1_500) != null)
            session.markRead().get(3, SECONDS)
            session.end()
        }
    }.isSuccess
    if (!completed) {
        println("Local demo failed")
        exitProcess(1)
    }
    println("Local demo completed")
}
