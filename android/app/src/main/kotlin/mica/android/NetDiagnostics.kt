package mica.android

import android.util.Log
import mica.protocol.Packet
import mica.protocol.Value

internal object NetDiagnostics {
    const val TAG = "MICA_NET"

    private val operational = Regex("\\b(?:FAILED|FAILURE|REJECT(?:ED)?|UNCONFIRMED)\\b")
    private val sensitive = Regex(
        "(?i)https?://|wss?://|\\b(?:token|password|phone|authorization|cookie|deviceId|instanceId|messageId|chatId)\\s*[:=]"
    )

    fun write(event: String) {
        if (event.length > 512 || event.any(Char::isISOControl) || sensitive.containsMatchIn(event)) return
        if (operational.containsMatchIn(event)) Log.i(TAG, event)
        else if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, event)
    }

    fun reply(stage: String, packet: Packet): String? {
        val fields = (packet.body as? Value.Object)?.fields
        val error = fields?.get("error")
        val nested = (error as? Value.Object)?.fields
        val raw = (error as? Value.Text)?.value ?: (nested?.get("code") as? Value.Text)?.value
        val code = safeCode(raw)
        write("$stage REPLY opcode=${packet.opcode} cmd=${packet.command} seq=${packet.sequence}" +
            " status=${if (packet.command == 1 && error == null) "OK" else "REJECTED"}" +
            if (raw != null) " code=${code ?: "unrecognized"}" else "")
        if (packet.opcode in 17..18) write(phoneReplyShape(packet).replace("token:", "token/"))
        return code
    }

    fun safeCode(raw: String?): String? = raw?.takeIf(::isSafeCode)

    private fun isSafeCode(code: String): Boolean =
        code in setOf("INVALID_CODE", "CODE_INVALID", "CODE_EXPIRED", "AUTH_CODE_EXPIRED",
            "APP_ID_REQUIRED", "ACCESS_GRANT_REQUIRED", "FAIL_LOGIN_TOKEN") ||
            code.length <= 56 && code.matches(
                Regex("(?:client|auth|proto|session|login|password|sms|access)(?:\\.[a-z]{2,18}(?:-[a-z]{2,18})?){1,3}")
            )
}

private val authTimingFields = setOf(
    "codeLength", "requestMaxDuration", "requestCountLeft", "altActionDuration",
    "expiresIn", "expiresAt", "retryAfter", "resendAfter"
)
private val deliveryFields = setOf("delivery", "deliveryMethod", "deliveryType", "codeDeliveryMethod")
private val safeDeliveryValues = setOf("SMS", "CALL", "VOICE", "FLASH_CALL", "PUSH", "IN_APP", "EMAIL")
private val authReplyFields = authTimingFields + deliveryFields + setOf(
    "token", "tokenAttrs", "passwordChallenge", "error", "code", "errorCode",
    "message", "localizedMessage", "title", "status"
)

internal fun phoneReplyShape(packet: Packet): String = buildString {
    append("AUTH SHAPE opcode=").append(packet.opcode)
    append(" body=").append(valueKind(packet.body))
    val fields = (packet.body as? Value.Object)?.fields ?: return@buildString
    appendShape(fields)
    val error = fields["error"]
    val nested = (error as? Value.Object)?.fields
    if (nested != null) {
        append(" errorObject")
        appendShape(nested)
    }
    if (packet.command != 1 || error != null) {
        val codeField = nested?.get("code")
        val raw = (error as? Value.Text)?.value ?: (codeField as? Value.Text)?.value
        append(" codeSource=").append(when {
            error is Value.Text -> "error"
            codeField != null -> "error.code"
            else -> "none"
        })
        append(" codePolicy=").append(when {
            raw == null -> "no-text-code"
            NetDiagnostics.safeCode(raw) == null -> "filtered"
            else -> "recognized"
        })
    }
}

private fun StringBuilder.appendShape(fields: Map<String, Value>) {
    append(" fields=[")
    append(authReplyFields.mapNotNull { name ->
        val value = fields[name] ?: return@mapNotNull null
        val shown = when {
            name in authTimingFields && value is Value.Integer &&
                value.value.signum() >= 0 && value.value.bitLength() <= 41 -> "=" + value.value
            name in deliveryFields && value is Value.Text && value.value in safeDeliveryValues -> "=" + value.value
            else -> ""
        }
        name + ":" + valueKind(value) + shown
    }.joinToString(","))
    append("] otherTypes=")
    append(fields.entries.asSequence().filter { it.key !in authReplyFields }
        .groupingBy { valueKind(it.value) }.eachCount().toSortedMap())
}

private fun valueKind(value: Value): String = when (value) {
    Value.Nil -> "nil"
    is Value.Bool -> "bool"
    is Value.Integer -> "int"
    is Value.Decimal -> "decimal"
    is Value.Text -> "text"
    is Value.Array -> "array"
    is Value.Object -> "map"
    else -> "binary"
}

// For the owner's screen only. Never log server prose or use it to authorize a session.
internal fun smsRejectionExplanation(packet: Packet): String? {
    if (packet.opcode != 18 || packet.command != 3) return null
    val fields = (packet.body as? Value.Object)?.fields ?: return null
    val message = (fields["localizedMessage"] as? Value.Text)?.value
        ?.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
        ?.trim()?.take(320)?.takeIf { it.isNotBlank() } ?: return null
    return "Ответ MAX при проверке кода\n$message"
}
