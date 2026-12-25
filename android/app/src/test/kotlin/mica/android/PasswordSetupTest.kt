package mica.android

import kotlinx.coroutines.runBlocking
import mica.network.*
import mica.protocol.Packet
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class PasswordSetupTest {
    private val secret = "Synthetic1#"
    private val email = "owner@example.invalid"
    private fun ok(op: Int, vararg fields: Pair<String, Value>) =
        Packet(10, 1, 1, op, LocalContract.fields(*fields))
    private fun track() = ok(112, "trackId" to Value.Text("test-track"))

    @Test fun delayedSmsAndEmailOnlyKeepThePendingFlowAlive() {
        assertEquals(120000L, loginPauseMs(AuthForm.Code, false))
        assertEquals(120000L, loginPauseMs(null, true))
        assertEquals(3000L, loginPauseMs(null, false))
    }

    @Test fun directLoginAndRealPasswordChallengesStaySeparate() {
        for (challenge in listOf(Value.Nil, LocalContract.fields(), LocalContract.fields("trackId" to Value.Text("test")))) {
            val needsPassword = (challenge as? Value.Object)?.fields?.isNotEmpty() == true
            val login = "tokenAttrs" to LocalContract.fields("LOGIN" to LocalContract.fields("token" to Value.Text("session")))
            val ops = mutableListOf<Int>()
            val flow = PhoneAuthorization { req ->
                ops.add(req.opcode)
                when (req.opcode) {
                    17 -> ok(17, "token" to Value.Text("temp"))
                    18 -> if (needsPassword) ok(18, "passwordChallenge" to challenge)
                        else ok(18, login, "error" to Value.Nil, "passwordChallenge" to challenge)
                    115 -> ok(115, login)
                    else -> error("unexpected")
                }
            }
            assertEquals(PhoneResult.AUTHORIZED, flow.login({ kind ->
                when (kind) {
                    PhoneInput.NUMBER -> "+12025550101"
                    PhoneInput.CODE -> "123456"
                    PhoneInput.PASSWORD -> secret
                }.toCharArray()
            }))
            assertEquals(if (needsPassword) listOf(17, 18, 115) else listOf(17, 18), ops)
            assertEquals(needsPassword, flow.passwordVerified)
            assertEquals("session", flow.sessionToken)
        }
    }

    @Test fun setupRequiresConfirmationAndNoReplay() = runBlocking {
        var saved = 0
        val ops = mutableListOf<Int>()
        val flow = PasswordSetup({ true }, { saved++ }) { op, body ->
            ops.add(op)
            if (op != 112) assertEquals(Value.Text("test-track"), body.fields["trackId"])
            if (op == 111) {
                assertEquals(Value.Text(secret), body.fields["password"])
                assertEquals(listOf(0,4).map { Value.Integer(it.toBigInteger()) },
                    (body.fields["expectedCapabilities"] as Value.Array).values)
            }
            if (op == 112) track() else ok(op)
        }
        assertEquals(PasswordSetup.Result.Invalid, flow.begin("short", email))
        assertTrue(ops.isEmpty())
        assertEquals(PasswordSetup.Result.Sent, flow.begin(secret, email))
        assertEquals(listOf(112,107,109), ops)
        assertEquals(0, saved)
        assertEquals(PasswordSetup.Result.Saved, flow.confirm("123456"))
        assertEquals(PasswordSetup.Result.Invalid, flow.confirm("123456"))
        assertEquals(listOf(112,107,109,110,111), ops)
        assertEquals(1, saved)
        assertFalse(flow.inProgress)
    }

    @Test fun wrongCodeAndChangedAccountDoNotInstallPassword() = runBlocking {
        var current = true
        val ops = mutableListOf<Int>()
        val flow = PasswordSetup({ current }, { fail() }) { op, _ ->
            ops.add(op)
            when(op) {
                112 -> track()
                110 -> ok(110, "error" to Value.Text("wrong"))
                else -> ok(op)
            }
        }
        assertEquals(PasswordSetup.Result.Sent, flow.begin(secret, email))
        assertEquals(PasswordSetup.Result.CodeRejected, flow.confirm("0000"))
        current = false
        assertEquals(PasswordSetup.Result.Disconnected, flow.confirm("1111"))
        assertEquals(listOf(112,107,109,110), ops)
        flow.close()
        assertFalse(flow.inProgress)
    }

    @Test fun unknownFinalResultCannotBeRetried() = runBlocking {
        val flow = PasswordSetup({ true }, { fail() }) { op, _ ->
            when(op) { 112 -> track(); 111 -> error("timeout"); else -> ok(op) }
        }
        flow.begin(secret, email)
        assertEquals(PasswordSetup.Result.Unknown, flow.confirm("1234"))
        assertEquals(PasswordSetup.Result.Invalid, flow.confirm("1234"))
    }
}
