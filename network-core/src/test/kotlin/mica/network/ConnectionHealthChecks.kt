package mica.network

import mica.protocol.Packet
import mica.protocol.Value
import java.util.concurrent.TimeoutException

internal fun checkConnectionHealth() {
    check(ConnectionHealth.requestBody().fields == mapOf("interactive" to Value.Bool(true)))
    val ok = Packet(10, 1, 1, 1, Value.Nil)
    check(ConnectionHealth.classify(ok) == HealthResult.OK)
    check(ConnectionHealth.classify(ok.copy(body = Value.Object(emptyMap()))) == HealthResult.OK)
    check(ConnectionHealth.classify(ok.copy(command = 3)) == HealthResult.STOP)
    check(ConnectionHealth.classify(ok.copy(opcode = 19)) == HealthResult.STOP)
    check(ConnectionHealth.classify(ok.copy(body = Value.Object(mapOf("error" to Value.Text("denied"))))) == HealthResult.STOP)
    check(ConnectionHealth.classify(ok.copy(body = Value.Text("unexpected"))) == HealthResult.STOP)
    for (p in NetworkProblem.entries) {
        val retry = p in setOf(NetworkProblem.DNS, NetworkProblem.TCP, NetworkProblem.TRANSPORT, NetworkProblem.TIMEOUT)
        check(ReconnectPolicy.retryable(p) == retry)
        check(ConnectionHealth.classifyFailure(p, TimeoutException()) == if (retry) HealthResult.RETRY else HealthResult.STOP)
    }
    check(ConnectionHealth.classifyFailure(null, TimeoutException()) == HealthResult.RETRY)
    check(ConnectionHealth.classifyFailure(null, IllegalStateException()) == HealthResult.STOP)
    check((1..ReconnectPolicy.MAX_RETRIES).map(ReconnectPolicy::delayMillis) == listOf(2000L, 5000L, 10000L))
    println("PASS heartbeat request, response, failure classification, bounded reconnect")
}
