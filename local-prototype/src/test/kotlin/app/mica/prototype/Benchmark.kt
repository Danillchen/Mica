package app.mica.prototype

import app.mica.prototype.connection.ConnectionManager
import app.mica.prototype.protocol.Operation
import app.mica.prototype.transport.TestTls
import java.lang.management.ManagementFactory
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

fun main(args: Array<String>) {
    val directory = Path.of(args.single())
    val jvm = ManagementFactory.getRuntimeMXBean()
    val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
    val memory = ManagementFactory.getMemoryMXBean()
    val trust = TestTls.client(directory.resolve("trust.p12"), "changeit".toCharArray())
    fun sample(label: String) {
        val heap = memory.heapMemoryUsage
        println("$label heap_used_bytes=${heap.used} heap_committed_bytes=${heap.committed}")
    }

    LoopbackServer(directory, { peer, _ ->
        while (true) {
            val request = peer.read()
            peer.reply(request, request.text)
        }
    }).use { server ->
        ConnectionManager(trust, server.port, requestTimeout = 5_000).use { client ->
            client.start().get(5, TimeUnit.SECONDS)
            println("jvm_uptime_to_active_ms=${jvm.uptime}")
            sample("ready")
            val idleStart = System.nanoTime()
            val idleCpu = os.processCpuTime
            Thread.sleep(1_500)
            println("idle_wall_ms=${(System.nanoTime() - idleStart) / 1_000_000} idle_cpu_ms=${(os.processCpuTime - idleCpu) / 1_000_000}")
            sample("idle")

            val payload = "x".repeat(256)
            fun batch() {
                val requests = List(16) { client.request(Operation.SEND, payload) }
                requests.forEach { check(it.get(5, TimeUnit.SECONDS) == payload) }
            }
            repeat(40) { batch() }
            repeat(3) { run ->
                val samples = LongArray(3_200)
                val cpu = os.processCpuTime
                val start = System.nanoTime()
                repeat(200) { batch ->
                    val requests = List(16) { index ->
                        val sent = System.nanoTime()
                        client.request(Operation.SEND, payload).thenApply {
                            samples[batch * 16 + index] = System.nanoTime() - sent
                            check(it == payload)
                        }
                    }
                    requests.forEach { it.get(5, TimeUnit.SECONDS) }
                }
                val seconds = (System.nanoTime() - start) / 1e9
                val cpuMs = (os.processCpuTime - cpu) / 1e6
                samples.sort()
                fun percentile(p: Double) = samples[ceil(samples.size * p).toInt() - 1] / 1e6
                println(String.format(
                    Locale.ROOT, "run=%d requests=%d req_per_sec=%.0f wall_ms=%.1f cpu_ms=%.1f p50_ms=%.3f p95_ms=%.3f",
                    run + 1, samples.size, samples.size / seconds, seconds * 1e3, cpuMs, percentile(.50), percentile(.95)
                ))
                sample("load${run + 1}")
            }
            val closing = System.nanoTime()
            client.close()
            eventually { server.closedConnections.get() == 1 }
            println("shutdown_ms=${(System.nanoTime() - closing) / 1_000_000} accepted=${server.accepted.get()}")
        }
    }
    check(Thread.getAllStackTraces().keys.none { it.isAlive && it.name.startsWith("mica-") })
    sample("closed")
}
