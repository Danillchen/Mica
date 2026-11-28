package mica.ws

import java.util.concurrent.TimeUnit

enum class AuthState { IDLE, WAITING_FOR_CONFIRMATION, AUTHORIZED, ENDED }
data class SyntheticQr(val displayText: String)

class Session(private val client: Client) : AutoCloseable {
    var authState = AuthState.IDLE
        private set
    private var attempt: String? = null

    fun start() = client.start()
    fun beginQr(display: (SyntheticQr) -> Unit) {
        check(authState == AuthState.IDLE)
        val result = client.request(Op.QR_START).get(5, TimeUnit.SECONDS).payload
        attempt = result.get("attempt").asString
        authState = AuthState.WAITING_FOR_CONFIRMATION
        display(SyntheticQr(result.get("display").asString))
    }

    fun checkConfirmation(): Boolean {
        check(authState == AuthState.WAITING_FOR_CONFIRMATION)
        val result = client.request(Op.QR_STATUS, fields("attempt" to requireNotNull(attempt)))
            .get(5, TimeUnit.SECONDS).payload.get("status").asString
        return when (result) {
            "waiting" -> false
            "authorized" -> {
                attempt = null
                authState = AuthState.AUTHORIZED
                client.markAuthorized()
                true
            }
            else -> throw WireFailure(Failure.REMOTE)
        }
    }

    fun chats() = authorized(Op.CHATS)
    fun history() = authorized(Op.HISTORY, "chat" to "synthetic-chat")
    fun send(text: String) = authorized(Op.SEND, "text" to text)
    fun event(waitMs: Long) = client.event(waitMs)
    fun ping() = client.ping()

    private fun authorized(op: Op, vararg payload: Pair<String, String>): java.util.concurrent.CompletableFuture<Envelope> {
        check(authState == AuthState.AUTHORIZED)
        return client.request(op, fields(*payload))
    }

    fun end() {
        try {
            if (authState == AuthState.AUTHORIZED) authorized(Op.END).get(5, TimeUnit.SECONDS)
        } finally { close() }
    }

    override fun close() {
        attempt = null
        authState = AuthState.ENDED
        client.close()
    }
}
