package mica.network

import mica.protocol.Exchange
import mica.protocol.ExchangeResult
import mica.protocol.Packet
import mica.protocol.Value
import java.util.concurrent.ThreadLocalRandom

internal class MaxMobileContract(
    private val profile: DeviceProfile = DeviceProfile(),
    private val runtime: JvmRuntime = JvmRuntime.current(),
    private val clientSessionId: Int = ThreadLocalRandom.current().nextInt(1, Int.MAX_VALUE)
) : SessionContract {
    private val webResponses = MaxWebContract(profile)
    override val version = MaxSessionProtocol.VERSION
    override val requestCommand = 0
    override val firstSequence = 1
    override val openOpcode = 6
    override val authorization: AuthorizationContract get() = error("QR is unavailable on the mobile contract")

    override fun openingBody() = LocalContract.fields(
        "deviceId" to Value.Text(profile.installationId.toString()),
        "mt_instanceid" to Value.Text(profile.instanceId.toString()),
        "clientSessionId" to Value.Integer(clientSessionId.toBigInteger()),
        "userAgent" to profile.userAgent(runtime)
    )

    override fun isOpenReply(packet: Packet) = webResponses.isOpenReply(packet)
    override fun dispatch(packet: Packet, exchange: Exchange): ExchangeResult = webResponses.dispatch(packet, exchange)
}

internal enum class PhoneInput { NUMBER, CODE, PASSWORD }
internal enum class PhoneResult { AUTHORIZED, CANCELLED, INVALID_INPUT, INVALID_CODE, EXPIRED, DENIED,
    ACCESS_REQUIRED, REGISTRATION_REQUIRED, MALFORMED, ADDITIONAL_FACTOR_FAILED }

/** One attempt. No resend, profile sync, or persistence. Exceptions never include server payloads. */
internal class PhoneAuthorization(private val request: (AuthRequest) -> Packet) {
    fun login(read: (PhoneInput) -> CharArray?, notice: (String) -> Unit = {}): PhoneResult {
        val number = read(PhoneInput.NUMBER) ?: return PhoneResult.CANCELLED
        val start = try {
            if (number.size !in 8..16 || number.first() != '+' || number.drop(1).any { it !in '0'..'9' }) {
                return PhoneResult.INVALID_INPUT
            }
            request(AuthRequest(17, LocalContract.fields(
                "phone" to Value.Text(String(number)), "type" to Value.Text("START_AUTH"),
                "language" to Value.Text("ru")
            )))
        } finally {
            number.fill('\u0000')
        }
        val issued = start.body as? Value.Object ?: return PhoneResult.MALFORMED
        rejection(start, issued)?.let { return it }
        val temporary = issued.text("token") ?: return PhoneResult.MALFORMED
        notice("Code requested. Use the delivery method indicated by MAX.")
        val code = read(PhoneInput.CODE) ?: return PhoneResult.CANCELLED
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
        val challenge = body.fields["passwordChallenge"] as? Value.Object
        if (challenge != null) {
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
            return result(finalBody)
        }
        return result(body)
    }

    private fun result(body: Value.Object): PhoneResult {
        val attributes = body.fields["tokenAttrs"] as? Value.Object ?: return PhoneResult.MALFORMED
        val login = attributes.fields["LOGIN"] as? Value.Object
        if (login?.text("token") != null) return PhoneResult.AUTHORIZED
        if (attributes.fields["REGISTER"] is Value.Object) return PhoneResult.REGISTRATION_REQUIRED
        return PhoneResult.MALFORMED
    }

    private fun rejection(packet: Packet, body: Value.Object): PhoneResult? {
        val error = body.fields["error"]
        if (packet.command == 1 && error == null) return null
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
        (fields[key] as? Value.Text)?.value?.takeIf(String::isNotEmpty)
}
