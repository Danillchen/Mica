package mica.android

import kotlinx.coroutines.CancellationException
import mica.network.LocalContract
import mica.protocol.Packet
import mica.protocol.Value

internal fun loginPauseMs(form: AuthForm?, settingPassword: Boolean): Long =
    if (form == AuthForm.Code || form == AuthForm.Password || settingPassword) 120_000L else 3_000L

internal fun strongMaxPassword(value: String): Boolean =
    value.length in 6..256 && value.any { it in 'a'..'z' } && value.any { it in 'A'..'Z' } &&
        value.any { it in '0'..'9' } && value.any { it in "$#\\_@&*" } &&
        value.none { it.isWhitespace() || it.isISOControl() }

internal fun hasMaxPassword(profile: Value.Object?, contact: Value.Object?): Boolean =
    listOf(profile, contact).any { source ->
        val options = source?.fields?.get("profileOptions") as? Value.Array
        options?.values?.any { it == Value.Integer(2.toBigInteger()) } == true
    }

/** A short-lived setup bound to one authenticated connection. No account reset or automatic retry. */
internal class PasswordSetup(
    private val isCurrent: () -> Boolean,
    private val completed: () -> Unit,
    private val send: suspend (Int, Value.Object) -> Packet
) {
    enum class Result { Sent, Saved, Invalid, Refused, CodeRejected, Disconnected, Unknown }
    private var track: String? = null
    private var password: CharArray? = null
    private var closed = false
    private var busy = false
    val inProgress get() = !closed && (busy || track != null)

    fun close() {
        closed = true
        track = null
        password?.fill(0.toChar())
        password = null
    }

    private suspend fun call(op: Int, vararg fields: Pair<String, Value>): Value.Object? {
        check(!closed && isCurrent())
        val packet = send(op, LocalContract.fields(*fields))
        check(!closed && isCurrent())
        val body = packet.body as? Value.Object
        if (packet.opcode != op || packet.command != 1 || body?.fields?.get("error")?.let { it != Value.Nil } == true)
            return null
        if (packet.body == Value.Nil) return LocalContract.fields()
        return body?.takeUnless { it.fields["success"] == Value.Bool(false) ||
            it.fields["valid"] == Value.Bool(false) || it.fields["passwordChallenge"] is Value.Object }
    }

    suspend fun begin(secret: String, email: String): Result {
        if (busy || closed || track != null || !strongMaxPassword(secret) ||
            email.length !in 5..254 || !email.matches(Regex("[^@\\s]+@[^@\\s]+[.][^@\\s]+"))) return Result.Invalid
        busy = true
        try {
            val reply = call(112, "type" to Value.Integer(0.toBigInteger())) ?: return Result.Refused
            val id = (reply.fields["trackId"] as? Value.Text)?.value?.takeIf { it.isNotBlank() && it.length <= 2048 }
                ?: return Result.Refused
            val tracking = "trackId" to Value.Text(id)
            call(107, tracking, "password" to Value.Text(secret)) ?: return Result.Refused
            call(109, tracking, "email" to Value.Text(email)) ?: return Result.Refused
            track = id
            password = secret.toCharArray()
            return Result.Sent
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (_: Exception) {
            return Result.Disconnected
        } finally { busy = false }
    }

    suspend fun confirm(code: String): Result {
        val tracking = "trackId" to Value.Text(track ?: return Result.Invalid)
        if (closed || busy || code.length !in 4..12 || code.any { it !in '0'..'9' }) return Result.Invalid
        busy = true
        var sent = false
        try {
            call(110, tracking, "verifyCode" to Value.Text(code)) ?: return Result.CodeRejected
            val secret = String(checkNotNull(password))
            sent = true
            val saved = call(111, tracking, "password" to Value.Text(secret),
                "expectedCapabilities" to Value.Array(listOf(0, 4).map { Value.Integer(it.toBigInteger()) }))
            if (saved == null) return Result.Refused
            completed()
            return Result.Saved
        } catch (e: CancellationException) {
            close()
            throw e
        } catch (_: Exception) {
            return if (sent) Result.Unknown else Result.Disconnected
        } finally {
            if (sent) close()
            busy = false
        }
    }
}
