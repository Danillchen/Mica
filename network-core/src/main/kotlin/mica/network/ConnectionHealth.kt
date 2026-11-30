package mica.network

import mica.protocol.Packet
import mica.protocol.Value
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal object ReconnectPolicy {
    const val RETRY = 10
    const val MAX_RETRIES = 3
    fun retryable(problem: NetworkProblem?): Boolean = problem in setOf(
        NetworkProblem.DNS, NetworkProblem.TCP, NetworkProblem.TRANSPORT, NetworkProblem.TIMEOUT
    )
    fun delayMillis(attempt: Int): Long = when (attempt) {
        1 -> 2000
        2 -> 5000
        3 -> 10000
        else -> error("Invalid reconnect attempt")
    }
}

internal enum class HealthResult { OK, RETRY, STOP }

/** Per-connection worker: no credentials, no replay, no telemetry. */
internal class ConnectionHealth private constructor(private val network: Network) : AutoCloseable {
    private val stop = AtomicBoolean(false)
    private val outcome = AtomicReference(HealthResult.OK)
    val result: HealthResult get() = outcome.get()
    private val worker = Thread({ loop() }, "mica-heartbeat").apply { isDaemon = true }

    private fun loop() {
        try {
            while (!stop.get() && network.state == ConnectionState.OPEN) {
                Thread.sleep(30_000)
                if (stop.get() || network.state != ConnectionState.OPEN) break
                val future = network.request(1, requestBody(), 10000)
                val reply = try { future.get(11, TimeUnit.SECONDS) }
                catch (error: InterruptedException) { future.cancel(false); throw error }
                catch (error: Exception) {
                    future.cancel(false)
                    if (!stop.get()) fail(classifyFailure(network.failure, error))
                    return
                }
                if (stop.get()) return
                val verdict = classify(reply)
                if (verdict != HealthResult.OK) { fail(verdict); return }
                println("HEARTBEAT.OK")
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            if (!stop.get()) fail(classifyFailure(network.failure, error))
        }
    }

    private fun fail(value: HealthResult) {
        if (stop.get()) return
        outcome.set(value)
        println(if (value == HealthResult.RETRY) "HEARTBEAT.LOST; press Enter to reconnect."
            else "HEARTBEAT.REJECTED_OR_INVALID; press Enter to stop.")
        network.close()
    }

    override fun close() {
        stop.set(true)
        worker.interrupt()
        worker.join(1500)
    }

    companion object {
        fun start(network: Network): ConnectionHealth = ConnectionHealth(network).also { it.worker.start() }
        internal fun requestBody(): Value.Object = Value.Object(mapOf("interactive" to Value.Bool(true)))
        internal fun classify(reply: Packet): HealthResult {
            if (reply.opcode != 1 || reply.command != 1) return HealthResult.STOP
            val fields = (reply.body as? Value.Object)?.fields
            if (fields?.containsKey("error") == true) return HealthResult.STOP
            return if (reply.body == Value.Nil || fields != null) HealthResult.OK else HealthResult.STOP
        }
        internal fun classifyFailure(problem: NetworkProblem?, error: Throwable): HealthResult {
            if (problem != null) return if (ReconnectPolicy.retryable(problem)) HealthResult.RETRY else HealthResult.STOP
            val causes = generateSequence(error) { it.cause }.take(12).toList()
            val issue = causes.filterIsInstance<NetworkFailure>().firstOrNull()?.problem
            if (issue != null) return if (ReconnectPolicy.retryable(issue)) HealthResult.RETRY else HealthResult.STOP
            return if (causes.any { it is java.util.concurrent.TimeoutException ||
                    it is mica.protocol.ExchangeException && it.result == mica.protocol.ExchangeResult.TIMEOUT })
                HealthResult.RETRY else HealthResult.STOP
        }
        fun exitStatus(network: Network, outcome: HealthResult): Int = when {
            outcome == HealthResult.STOP -> 1
            outcome == HealthResult.RETRY || ReconnectPolicy.retryable(network.failure) -> ReconnectPolicy.RETRY
            network.failure != null -> 1
            else -> 0
        }
    }
}
