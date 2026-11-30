package mica.network

import mica.protocol.*
import java.net.URI

internal data class AuthRequest(val opcode: Int, val body: Value = Value.Nil)

internal class QrTicket(val id: String, val display: String, val ttlMs: Long, val pollMs: Long)

internal sealed interface QrResult {
    data object Waiting : QrResult
    data object Confirmed : QrResult
    class Authorized(val token: String) : QrResult
    data class Terminal(val state: AuthState) : QrResult
}

internal interface AuthorizationContract {
    fun begin(): AuthRequest
    fun ticket(packet: Packet): QrTicket
    fun poll(ticket: QrTicket): AuthRequest
    fun complete(ticket: QrTicket): AuthRequest
    fun result(packet: Packet, completion: Boolean): QrResult
    fun logout(): AuthRequest?
}

internal object LocalAuthorization : AuthorizationContract {
    override fun begin() = AuthRequest(LocalContract.QR_BEGIN)

    override fun ticket(packet: Packet): QrTicket {
        val body = packet.objectBody()
        return QrTicket(body.text("attempt"), body.text("display"),
            body.millis("ttlMs"), body.millis("pollMs"))
    }

    override fun poll(ticket: QrTicket) =
        AuthRequest(LocalContract.QR_POLL, LocalContract.fields("attempt" to Value.Text(ticket.id)))

    override fun complete(ticket: QrTicket) =
        AuthRequest(LocalContract.QR_COMPLETE, LocalContract.fields("attempt" to Value.Text(ticket.id)))

    override fun result(packet: Packet, completion: Boolean): QrResult {
        val body = packet.objectBody()
        return when (body.text("status")) {
            "waiting" -> QrResult.Waiting
            "confirmed" -> QrResult.Confirmed
            "authorized" -> QrResult.Authorized(body.text("token"))
            "passwordRequired" -> QrResult.Terminal(AuthState.PASSWORD_REQUIRED)
            "expired" -> QrResult.Terminal(AuthState.EXPIRED)
            "denied" -> QrResult.Terminal(AuthState.DENIED)
            else -> QrResult.Terminal(AuthState.FAILED)
        }
    }

    override fun logout() = AuthRequest(LocalContract.END)

    private fun Value.Object.millis(name: String): Long =
        integer(name)?.takeIf { it in 1..60_000 }
            ?: throw NetworkFailure(NetworkProblem.FORMAT)
}

/** One fresh, locally generated identity per manually initiated trial. */
internal class MaxWebContract(private val profile: DeviceProfile = DeviceProfile()) : SessionContract {
    override val version = MaxSessionProtocol.VERSION
    override val requestCommand = 0
    override val firstSequence = 1
    override val openOpcode = 6
    override val authorization = MaxWebAuthorization

    override fun openingBody() = fields(
        "deviceId" to Value.Text(profile.installationId.toString()),
        "userAgent" to profile.userAgent()
    )

    override fun isOpenReply(packet: Packet): Boolean {
        val fields = (packet.body as? Value.Object)?.fields
        val error = fields?.get("error")
        val kind = when (packet.command) {
            2 -> SessionReplyKind.NOT_FOUND
            3 -> SessionReplyKind.SERVER_ERROR
            SUCCESS -> when {
                fields == null -> throw NetworkFailure(NetworkProblem.FORMAT)
                error == null -> return true
                error == Value.Nil || error == Value.Text("") || error == Value.Bool(false) ->
                    SessionReplyKind.AMBIGUOUS_ERROR_FIELD
                else -> SessionReplyKind.ERROR_IN_SUCCESS
            }
            else -> throw NetworkFailure(NetworkProblem.FORMAT)
        }
        // Never propagate arbitrary strings, numeric identifiers, or localized messages.
        val code = when {
            error == Value.Text("APP_ID_REQUIRED") -> SessionErrorCode.APP_ID_REQUIRED
            error == Value.Text("FAIL_LOGIN_TOKEN") || fields?.get("message") == Value.Text("FAIL_LOGIN_TOKEN") ->
                SessionErrorCode.FAIL_LOGIN_TOKEN
            else -> null
        }
        val problem = if (kind == SessionReplyKind.AMBIGUOUS_ERROR_FIELD) NetworkProblem.FORMAT
            else NetworkProblem.APPLICATION_REJECTED
        val errorShape = when (error) {
            null -> "ABSENT"
            Value.Nil -> "NIL"
            is Value.Text -> if (error.value.matches(Regex("[A-Z][A-Z0-9_]{1,63}"))) "SYMBOLIC" else "TEXT"
            is Value.Integer -> "INTEGER"
            is Value.Object -> "MAP"
            is Value.Array -> "ARRAY"
            else -> "OTHER"
        }
        val bodyShape = if (fields == null) "NON_MAP" else "MAP"
        val shape = "body=$bodyShape error=$errorShape messagePresent=${fields?.containsKey("message") == true}"
        val candidate = ((error as? Value.Text) ?: ((error as? Value.Object)?.fields?.get("code") as? Value.Text))?.value
        val terminalCode = candidate?.takeIf { it.length <= 48 && SESSION_CODE_PATTERN.matches(it) }
        val message = fields?.get("message")
        val description = when {
            message == null -> "absent"
            message !is Value.Text -> "non-text"
            message.value.isBlank() -> "empty"
            message.value.equals("invalid payload", ignoreCase = true) -> "invalid payload"
            message.value.equals("unsupported version", ignoreCase = true) -> "unsupported version"
            message.value.equals("access denied", ignoreCase = true) -> "access denied"
            else -> "redacted"
        }
        val extras = fields?.keys?.count { it != "message" && it != "error" } ?: 0
        throw NetworkFailure(problem, sessionReply = SessionReplyDetail(
            kind, code, shape, terminalCode, packet.command, packet.opcode, description, extras
        ))
    }

    override fun dispatch(packet: Packet, exchange: Exchange): ExchangeResult = when (packet.command) {
        0 -> exchange.event(packet)
        SUCCESS, 2, 3 -> exchange.reply(packet)
        else -> throw NetworkFailure(NetworkProblem.FORMAT)
    }
}

internal object MaxWebAuthorization : AuthorizationContract {
    override fun begin() = AuthRequest(288, fields())

    override fun ticket(packet: Packet): QrTicket {
        val body = packet.objectBody()
        if (packet.command != SUCCESS || body.fields["error"] != null) throw AuthorizationDenied()
        if (body.fields["passwordChallenge"] is Value.Object) throw AdditionalFactor()
        val link = body.text("qrLink")
        val uri = runCatching { URI(link) }.getOrNull()
        if (uri?.scheme != "https" || uri.host !in setOf("max.ru", "web.max.ru") ||
            uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) {
            throw NetworkFailure(NetworkProblem.FORMAT)
        }
        val now = System.currentTimeMillis()
        val expires = body.integer("expiresAt")?.takeIf { it > 0 }
        val ttl = if (expires != null) {
            val epochMs = if (expires < 100_000_000_000L) expires * 1000 else expires
            epochMs - now
        } else body.integer("ttl")?.takeIf { it > 0 } ?: throw NetworkFailure(NetworkProblem.FORMAT)
        if (ttl <= 0) throw java.util.concurrent.TimeoutException()
        val advertised = body.integer("pollingInterval") ?: 0L
        if (advertised < 0) throw NetworkFailure(NetworkProblem.FORMAT)
        val interval = when {
            advertised == 0L -> 5000L
            advertised < 100L -> advertised * 1000
            else -> advertised
        }.coerceAtLeast(1000)
        return QrTicket(body.text("trackId"), link, ttl.coerceAtMost(60_000), interval)
    }

    override fun poll(ticket: QrTicket) = AuthRequest(289, fields("trackId" to Value.Text(ticket.id)))

    override fun complete(ticket: QrTicket) = AuthRequest(291, fields("trackId" to Value.Text(ticket.id)))

    override fun result(packet: Packet, completion: Boolean): QrResult {
        val body = packet.objectBody()
        if (body.fields["passwordChallenge"] is Value.Object) return QrResult.Terminal(AuthState.PASSWORD_REQUIRED)
        if (packet.command != SUCCESS || body.fields["error"] != null) return QrResult.Terminal(AuthState.DENIED)
        val tokenAttrs = body.fields["tokenAttrs"] as? Value.Object
        val login = tokenAttrs?.fields?.get("LOGIN") as? Value.Object
        val token = ((login?.fields?.get("token") ?: body.fields["token"]) as? Value.Text)?.value
        if (!token.isNullOrEmpty()) return QrResult.Authorized(token)
        if (completion) return QrResult.Terminal(AuthState.FAILED)
        val status = body.fields["status"] as? Value.Object ?: throw NetworkFailure(NetworkProblem.FORMAT)
        return when ((status.fields["loginAvailable"] as? Value.Bool)?.value) {
            true -> QrResult.Confirmed
            false -> QrResult.Waiting
            null -> throw NetworkFailure(NetworkProblem.FORMAT)
        }
    }

    // Close the transport and erase local session state without invoking profile synchronization.
    override fun logout(): AuthRequest? = null
}

internal class AuthorizationDenied : IllegalStateException("Authentication denied")
internal class AdditionalFactor : IllegalStateException("Additional factor required")

private const val SUCCESS = 1
// Alphabetic words only. Reject free text, numbers, UUIDs, URLs and control characters.
private val SESSION_CODE_PATTERN = Regex("[A-Za-z]{2,16}(?:[._-][A-Za-z]{2,16}){1,4}")
private fun Packet.objectBody(): Value.Object =
    body as? Value.Object ?: throw NetworkFailure(NetworkProblem.FORMAT)
private fun Value.Object.text(name: String): String =
    (fields[name] as? Value.Text)?.value?.takeIf { it.isNotEmpty() }
        ?: throw NetworkFailure(NetworkProblem.FORMAT)
private fun Value.Object.integer(name: String): Long? = when (val field = fields[name]) {
    null, Value.Nil -> null
    is Value.Integer -> field.value.longValueExact()
    else -> throw NetworkFailure(NetworkProblem.FORMAT)
}
private fun fields(vararg items: Pair<String, Value>) = Value.Object(mapOf(*items))
