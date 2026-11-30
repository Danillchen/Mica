package mica.network

import mica.protocol.Value

private val confidentialLabel = Regex(
    """(?i)\b(?:token|session[_ -]?id|device[_ -]?id|instance[_ -]?id|password|passwd|phone|email|otp|secret|authorization|cookie|api[_ -]?key)\b["']?\s*[:=]\s*(?:"[^"]*"|'[^']*'|(?:Bearer\s+)?[^\s,;}]+)"""
)
private val confidentialValue = Regex(
    """(?i)https?://[^\s]+|[\w.+-]+@[\w.-]+\.[a-z]{2,}|\b[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\b|(?<!\w)\+?\d(?:[ .()\-]*\d){5,}(?!\w)|[a-z0-9_+/=-]{24,}"""
)

internal fun terminalText(text: String): String = buildString {
    val sanitized = confidentialValue.replace(confidentialLabel.replace(text, "[hidden]"), "[hidden]")
    sanitized.take(1024).forEach {
        if (it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()) {
            append("\\u").append(it.code.toString(16).padStart(4, '0'))
        } else append(it)
    }
    if (sanitized.length > 1024) append("…")
}

internal fun sessionExtra(name: String, value: Value): String {
    val label = terminalText(name).take(100)
    val type = value::class.simpleName
    val preview = when (name) {
        "field", "parameter", "reason", "type", "code", "title", "localizedMessage" ->
            (value as? Value.Text)?.let { terminalText(it.value) }
        "version", "expectedVersion", "status" -> (value as? Value.Integer)?.value
            ?.takeIf { it.signum() >= 0 && it.bitLength() <= 10 }?.toString()
        else -> null
    }
    return "$label ($type)" + (preview?.let { " = $it" } ?: "")
}
