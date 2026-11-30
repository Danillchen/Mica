package mica.android

import mica.protocol.Packet
import mica.protocol.Value
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneReplyDiagnosticsTests {
    @Test fun reportsTimingAndChannelWithoutSecrets() {
        val body = Value.Object(mapOf(
            "token" to Value.Text("synthetic-token"),
            "+12025550101" to Value.Text("123456"),
            "requestMaxDuration" to Value.Integer(60.toBigInteger()),
            "deliveryMethod" to Value.Text("SMS"),
            "retryAfter" to Value.Text("must-not-print")
        ))
        val result = phoneReplyShape(Packet(10, 1, 1, 17, body))
        assertTrue("requestMaxDuration:int=60" in result)
        assertTrue("deliveryMethod:text=SMS" in result)
        assertTrue("token:text" in result)
        for (secret in listOf("synthetic-token", "+12025550101", "123456", "must-not-print")) {
            assertFalse(secret in result)
        }
    }

    @Test fun distinguishesFilteredCodeFromMissingCodeWithoutPrintingIt() {
        fun shape(error: Value) = phoneReplyShape(
            Packet(10, 3, 1, 18, Value.Object(mapOf("error" to error)))
        )
        val result = shape(Value.Object(mapOf("code" to Value.Text("private-value"))))
        assertTrue("codeSource=error.code codePolicy=filtered" in result)
        assertFalse("private-value" in result)
        assertTrue("codePolicy=no-text-code" in shape(Value.Integer(1.toBigInteger())))
        assertTrue("codePolicy=recognized" in shape(Value.Text("INVALID_CODE")))
    }
}
