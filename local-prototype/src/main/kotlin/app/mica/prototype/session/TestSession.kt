package app.mica.prototype.session

import app.mica.prototype.connection.ConnectionManager
import app.mica.prototype.protocol.Operation
import java.util.concurrent.TimeUnit

class TestSession(private val connection: ConnectionManager) : AutoCloseable {
    fun start() = connection.start()
    fun chats() = connection.request(Operation.CHATS)
    fun history() = connection.request(Operation.HISTORY)
    fun send(text: String) = connection.request(Operation.SEND, text)
    fun markRead() = connection.request(Operation.READ)
    fun nextMessage(waitMillis: Long) = connection.nextEvent(waitMillis)
    fun end(): String = try {
        connection.request(Operation.CLOSE).get(3, TimeUnit.SECONDS)
    } finally {
        close()
    }
    override fun close() = connection.close()
}
