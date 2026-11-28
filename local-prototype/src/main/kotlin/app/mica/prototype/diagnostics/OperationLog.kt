package app.mica.prototype.diagnostics

import app.mica.prototype.protocol.Operation
import java.time.Instant

enum class Outcome { OK, TIMEOUT, TRANSPORT, TLS, PROTOCOL, CAPACITY, STOPPED, SERVER }
enum class Direction { OUT, IN, LOCAL }

data class LogEntry(
    val time: Instant,
    val direction: Direction,
    val operation: Operation?,
    val bytes: Int?,
    val elapsedMicros: Long?,
    val outcome: Outcome
)

fun interface OperationLog {
    fun record(entry: LogEntry)

    companion object {
        val silent = OperationLog {}
        val console = OperationLog { println(it) }
    }
}
