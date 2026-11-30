package mica.network

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.URI
import mica.protocol.Packet
import mica.protocol.Value

fun main(args: Array<String>) {
    check(args.size == 1)
    val payload = "https://example.invalid/synthetic/РњРёРєР°?ticket=test-вњ“"
    val image = LocalQr.image(payload)
    val width = image.width
    val height = image.height
    val pixels = image.getRGB(0, 0, width, height, null, 0, width)
    val decoded = QRCodeReader().decode(
        BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels))),
        mapOf(DecodeHintType.PURE_BARCODE to true)
    )
    check(decoded.text == payload)
    check((0 until width).all { image.getRGB(it, 0) == -1 && image.getRGB(it, height - 1) == -1 })
    check(runCatching { LocalQr.image("x".repeat(2049)) }.isFailure)
    println("PASS local QR raster, quiet border, Unicode round trip and size bound")

    check(Launch.parse(emptyArray()) == null)
    check(Launch.parse(arrayOf("--real", "wss://example.invalid/auth")) == null)
    check(Launch.parse(arrayOf("--local", "0", "fixture.p12")) == null)
    check(Launch.parse(arrayOf("--real")) == Launch.Real(launchConfirmed = false))
    check(Launch.parse(arrayOf("--real", "--confirm-launch")) == Launch.Real(launchConfirmed = true))
    check(Launch.parse(arrayOf("--local", "443", "fixture.p12")) is Launch.Local)
    println("PASS explicit mode selection and rejection of user-supplied real endpoints")

    val endpoint = URI("wss://example.invalid/auth")
    check(runCatching { FirstRealLogin.target(endpoint, launchConfirmed = true) }.isFailure)
    check(runCatching { FirstRealLogin.target(FirstRealLogin.endpoint, launchConfirmed = false) }.isFailure)
    check(FirstRealLogin.target(FirstRealLogin.endpoint, launchConfirmed = true).userAgent == "Mica")
    val target = WssTarget.real(endpoint, setOf(endpoint))
    check(target.uri == endpoint && target.trust.protocol == "TLS")
    for (address in listOf(
        "ws://example.invalid/auth", "wss://user@example.invalid/auth", "wss://example.invalid:444/auth",
        "wss://example.invalid/auth?token=synthetic", "wss://example.invalid/auth#fragment",
        "wss://example.invalid/a/../auth", "wss://other.invalid/auth", "wss://example.invalid/other"
    )) {
        val candidate = URI(address)
        val allowlist = if (address.endsWith("invalid/other") || address.contains("other.invalid"))
            setOf(endpoint) else setOf(candidate)
        check(runCatching { WssTarget.real(candidate, allowlist) }.isFailure)
    }
    println("PASS real mode explicit confirmation, strict address policy and standard TLS context")

    val contract = MaxWebContract()
    val profile = contract.openingBody().fields
    check(profile.keys == setOf("deviceId", "userAgent"))
    check((profile["userAgent"] as Value.Object).fields == mapOf(
        "deviceType" to Value.Text("WEB"), "deviceName" to Value.Text("Mica"),
        "appVersion" to Value.Text(MaxClientCompatibility.ADVERTISED_APP_VERSION), "buildNumber" to Value.Integer(216.toBigInteger()),
        "locale" to Value.Text("ru"), "timezone" to Value.Text("UTC"), "screen" to Value.Text("1280x720")
    ))
    check(MaxWebContract().openingBody().fields["deviceId"] != profile["deviceId"])
    val auth = contract.authorization
    fun reply(op: Int, vararg values: Pair<String, Value>, cmd: Int = 1) =
        Packet(10, cmd, 2, op, Value.Object(mapOf(*values)))
    check(runCatching { contract.isOpenReply(reply(6, cmd = 3)) }.exceptionOrNull() is NetworkFailure)
    val begin = auth.begin()
    val issued = reply(begin.opcode, "trackId" to Value.Text("synthetic-id"),
        "qrLink" to Value.Text("https://max.ru/synthetic"), "ttl" to Value.Integer(3000.toBigInteger()))
    val ticket = auth.ticket(issued)
    val poll = auth.poll(ticket)
    check(poll.body == Value.Object(mapOf("trackId" to Value.Text("synthetic-id"))))
    check(auth.result(reply(poll.opcode, "status" to Value.Object(mapOf("loginAvailable" to Value.Bool(false)))),
        completion = false) == QrResult.Waiting)
    check(auth.result(reply(poll.opcode, "status" to Value.Object(mapOf("loginAvailable" to Value.Bool(true)))),
        completion = false) == QrResult.Confirmed)
    val complete = auth.complete(ticket)
    check(auth.result(reply(complete.opcode, "token" to Value.Text("synthetic")), completion = true) is QrResult.Authorized)
    check(auth.result(reply(complete.opcode, "passwordChallenge" to Value.Object(emptyMap())),
        completion = true) == QrResult.Terminal(AuthState.PASSWORD_REQUIRED))
    check(auth.result(reply(complete.opcode, cmd = 3), completion = true) == QrResult.Terminal(AuthState.DENIED))
    check(auth.logout() == null)
    println("PASS Web profile, QR response mapping, refusal and factor handling without synchronization")
}
