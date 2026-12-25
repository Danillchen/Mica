package mica.network

import mica.protocol.Exchange
import mica.protocol.ExchangeResult
import mica.protocol.Packet
import mica.protocol.Value

internal class MaxMobileContract(
    private val profile: DeviceProfile = DeviceProfile()
) : SessionContract {
    private val webResponses = MaxWebContract(profile)
    override val version = MaxClientCompatibility.WIRE_VERSION
    override val requestCommand = 0
    override val firstSequence = 1
    override val openOpcode = 6
    override val authorization: AuthorizationContract get() = error("QR is unavailable on the mobile contract")

    override fun openingBody() = LocalContract.fields(
        "deviceId" to Value.Text(profile.installationId.toString()),
        "mt_instanceid" to Value.Text(profile.instanceId.toString()),
        "clientSessionId" to Value.Integer(profile.clientSessionId.toBigInteger()),
        "userAgent" to profile.userAgent(web = false)
    )

    override fun isOpenReply(packet: Packet) = webResponses.isOpenReply(packet)
    override fun dispatch(packet: Packet, exchange: Exchange): ExchangeResult = webResponses.dispatch(packet, exchange)
}

internal enum class PhoneInput { NUMBER, CODE, PASSWORD }
internal enum class PhoneResult { AUTHORIZED, CANCELLED, INVALID_INPUT, INVALID_CODE, EXPIRED, DENIED,
    ACCESS_REQUIRED, REGISTRATION_REQUIRED, MALFORMED, ADDITIONAL_FACTOR_FAILED }

internal class CodeChallenge(body: Value.Object) {
    private fun Value.Object.timing(key: String) = (fields[key] as? Value.Integer)?.value
        ?.takeIf { it.signum() >= 0 && it.bitLength() <= 31 }?.toLong()

    // MAX reports the code request interval in milliseconds.
    val delayMillis = maxOf(body.timing("resendAfter") ?: body.timing("requestMaxDuration") ?: 60_000L,
        body.timing("retryAfter") ?: 0L)
    val canResend = body.timing("requestCountLeft") != 0L
    var resendRequested = false
        private set

    fun requestResend() {
        if (canResend) resendRequested = true
    }
}

/** Only an explicit user action can request another code. */
internal class PhoneAuthorization(private val request: (AuthRequest) -> Packet) {
    fun login(read: (PhoneInput) -> CharArray?, notice: (String) -> Unit = {}): PhoneResult =
        loginInteractive(read, { read(PhoneInput.CODE) }, notice)

    fun loginInteractive(read: (PhoneInput) -> CharArray?, readCode: (CodeChallenge) -> CharArray?,
                         notice: (String) -> Unit = {}): PhoneResult {
        sessionToken = null
        passwordVerified = false
        val number = read(PhoneInput.NUMBER) ?: return PhoneResult.CANCELLED
        val phone = try {
            if (number.size !in 8..16 || number.first() != '+' || number.drop(1).any { it !in '0'..'9' }) {
                return PhoneResult.INVALID_INPUT
            }
            Value.Text(String(number))
        } finally {
            number.fill('\u0000')
        }
        var temporary: String? = null
        val code: CharArray
        while (true) {
            val fields = mutableMapOf<String, Value>(
                "phone" to phone, "language" to Value.Text("ru"),
                "type" to Value.Text(if (temporary == null) "START_AUTH" else "RESEND")
            )
            temporary?.let { fields["token"] = Value.Text(it) }
            val start = request(AuthRequest(17, Value.Object(fields)))
            val issued = start.body as? Value.Object ?: return PhoneResult.MALFORMED
            rejection(start, issued)?.let { return it }
            temporary = issued.text("token") ?: return PhoneResult.MALFORMED
            notice("Code requested. Use the delivery method indicated by MAX.")
            val challenge = CodeChallenge(issued)
            val entered = readCode(challenge)
            if (!challenge.resendRequested) {
                code = entered ?: return PhoneResult.CANCELLED
                break
            }
            entered?.fill('\u0000')
        }
        val verified = try {
            if (code.size !in 1..32 || code.any { it !in '0'..'9' }) return PhoneResult.INVALID_INPUT
            request(AuthRequest(18, LocalContract.fields(
                "token" to Value.Text(temporary), "verifyCode" to Value.Text(String(code)),
                "authTokenType" to Value.Text("CHECK_CODE")
            )))
        } finally {
            code.fill('\u0000')
        }
        val body = verified.body as? Value.Object ?: return PhoneResult.MALFORMED
        rejection(verified, body)?.let { return it }
        // An optional challenge can be null or an empty object for a direct SMS login.
        // Never skip an actual challenge or infer permission from a registration ticket.
        val supplied = body.fields["passwordChallenge"]
        val challenge = supplied as? Value.Object
        if (supplied != null && supplied != Value.Nil && challenge == null) return PhoneResult.MALFORMED
        if (challenge != null && challenge.fields.isNotEmpty()) {
            val track = challenge.text("trackId") ?: return PhoneResult.MALFORMED
            notice("Additional password required.")
            val password = read(PhoneInput.PASSWORD) ?: return PhoneResult.CANCELLED
            val complete = try {
                if (password.size !in 1..256) return PhoneResult.INVALID_INPUT
                request(AuthRequest(115, LocalContract.fields(
                    "password" to Value.Text(String(password)), "trackId" to Value.Text(track)
                )))
            } finally {
                password.fill('\u0000')
            }
            val finalBody = complete.body as? Value.Object ?: return PhoneResult.MALFORMED
            rejection(complete, finalBody)?.let {
                return if (it == PhoneResult.DENIED) PhoneResult.ADDITIONAL_FACTOR_FAILED else it
            }
            return result(finalBody).also { passwordVerified = it == PhoneResult.AUTHORIZED }
        }
        return result(body)
    }

    var passwordVerified: Boolean = false
        private set

    var sessionToken: String? = null
        private set

    private fun result(body: Value.Object): PhoneResult {
        val attributes = body.fields["tokenAttrs"] as? Value.Object ?: return PhoneResult.MALFORMED
        val login = attributes.fields["LOGIN"] as? Value.Object
        val token = login?.text("token")
        if (token != null) {
            sessionToken = token
            return PhoneResult.AUTHORIZED
        }
        if (attributes.fields["REGISTER"] is Value.Object) return PhoneResult.REGISTRATION_REQUIRED
        return PhoneResult.MALFORMED
    }

    private fun rejection(packet: Packet, body: Value.Object): PhoneResult? {
        val error = body.fields["error"]
        if (packet.command == 1 && (error == null || error == Value.Nil)) return null
        // Exact categories only. An unknown rejection must not be called an App-ID failure.
        val code = (error as? Value.Text)?.value ?: (error as? Value.Object)?.text("code")
        return when (code) {
            "INVALID_CODE", "CODE_INVALID" -> PhoneResult.INVALID_CODE
            "CODE_EXPIRED", "AUTH_CODE_EXPIRED" -> PhoneResult.EXPIRED
            "APP_ID_REQUIRED", "ACCESS_GRANT_REQUIRED" -> PhoneResult.ACCESS_REQUIRED
            else -> PhoneResult.DENIED
        }
    }

    private fun Value.Object.text(key: String): String? =
        (fields[key] as? Value.Text)?.value?.takeIf(String::isNotBlank)
}
