package mica.network

import mica.protocol.Value
import java.util.concurrent.TimeUnit

internal data class LoginReply(val body: Value.Object, val replacement: String?)

internal fun loginSession(network: Network, token: String, inspect: (mica.protocol.Packet) -> Unit = {}): LoginReply? {
    val reply = network.request(19, LocalContract.fields(
        "token" to Value.Text(token),
        "interactive" to Value.Bool(true),
        "presenceSync" to Value.Integer((-1).toBigInteger())
    ), 10000).get(11, TimeUnit.SECONDS)
    inspect(reply)
    val body = reply.body as? Value.Object ?: return null
    if (reply.command != 1 || body.fields["error"]?.let { it != Value.Nil } == true ||
        body.fields.keys.none { it != "error" }) return null
    val replacement = (body.fields["token"] as? Value.Text)?.value?.takeIf { it.isNotBlank() && it != token }
    return LoginReply(body, replacement)
}
