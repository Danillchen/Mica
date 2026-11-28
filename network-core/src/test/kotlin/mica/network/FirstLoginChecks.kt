package mica.network

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.URI

fun main(args: Array<String>) {
    check(args.size == 1)
    val payload = "https://example.invalid/synthetic/Мика?ticket=test-✓"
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
    check(Launch.parse(arrayOf("--real")) == Launch.Real)
    check(Launch.parse(arrayOf("--local", "443", "fixture.p12")) is Launch.Local)
    println("PASS explicit mode selection and rejection of user-supplied real endpoints")

    val endpoint = URI("wss://example.invalid/auth")
    check(runCatching { FirstRealLogin.target(endpoint) }.isFailure)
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
    println("PASS real mode deny-by-default, strict address policy and standard TLS context")
}
