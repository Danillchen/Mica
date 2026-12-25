package mica.android

import mica.network.*
import mica.protocol.Packet
import mica.protocol.Value
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneReplyDiagnosticsTests {
    @Test fun explicitResendUsesLatestTokenAndHonorsServerLimit() {
        var calls = 0
        val flow = PhoneAuthorization { req ->
            val fields = (req.body as Value.Object).fields
            when (++calls) {
                1 -> assertTrue(fields["type"] == Value.Text("START_AUTH"))
                2 -> {
                    assertTrue(fields["type"] == Value.Text("RESEND"))
                    assertTrue(fields["token"] == Value.Text("test1"))
                }
                3 -> {
                    assertTrue(req.opcode == 18 && fields["token"] == Value.Text("test2"))
                    assertTrue(fields["verifyCode"] == Value.Text("123456"))
                }
                else -> error("unexpected retry")
            }
            Packet(10, 1, calls, req.opcode, Value.Object(mapOf(
                "token" to Value.Text("test$calls"),
                "requestMaxDuration" to Value.Integer(60_000.toBigInteger()),
                "requestCountLeft" to Value.Integer((2 - calls).toBigInteger()),
                "tokenAttrs" to Value.Object(mapOf("LOGIN" to Value.Object(mapOf("token" to Value.Text("ok")))))
            )))
        }
        val result = flow.loginInteractive({ "+12025550101".toCharArray() }, { challenge ->
            assertTrue(challenge.delayMillis == 60_000L)
            assertTrue(challenge.canResend == (calls == 1))
            challenge.requestResend()
            if (calls == 1) null else "123456".toCharArray()
        })
        assertTrue(calls == 3 && result == PhoneResult.AUTHORIZED)
    }

    @Test fun onlyShowLocalizedRejectionOnTheSmsScreen() {
        val fields = Value.Object(mapOf("localizedMessage" to Value.Text("Срок действия кода истёк"),
            "error" to Value.Text("private-value")))
        val packet = Packet(10, 3, 1, 18, fields)
        assertTrue(smsRejectionExplanation(packet)?.endsWith("истёк") == true)
        assertFalse("истёк" in phoneReplyShape(packet))
        assertTrue(smsRejectionExplanation(packet.copy(command = 1)) == null)
    }

    @Test fun reportsTimingAndChannelWithoutSecrets() {
        val body = Value.Object(mapOf(
            "token" to Value.Text("synthetic-token"),
            "+12025550101" to Value.Text("123456"),
            "requestMaxDuration" to Value.Integer(60_000.toBigInteger()),
            "deliveryMethod" to Value.Text("SMS"),
            "retryAfter" to Value.Text("must-not-print")
        ))
        val result = phoneReplyShape(Packet(10, 1, 1, 17, body))
        assertTrue("requestMaxDuration:int=60000" in result)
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
