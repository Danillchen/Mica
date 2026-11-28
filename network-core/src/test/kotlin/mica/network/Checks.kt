package mica.network

import mica.protocol.*
import java.nio.file.Path
import java.util.concurrent.*

private fun until(action: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
    while (!action()) {
        check(System.nanoTime() < deadline) { "Expected state did not arrive" }
        Thread.sleep(5)
    }
}

fun main(args: Array<String>) {
    val directory = Path.of(args.single())
    val trust = loopbackTrust(directory.resolve("trust.p12"))
    var passed = 0
    fun test(name: String, action: () -> Unit) {
        action()
        passed++
        println("PASS $name")
    }

    test("WSS binary writes, binary fragmentation, JSON, event, reverse correlation and ping") {
        Fixture(directory) { peer ->
            val first = peer.request()
            val second = peer.request()
            check(first.body == Value.Text("binary synthetic"))
            peer.frame(1, """{"ver":10,"cmd":1,"seq":${second.sequence},"opcode":${second.opcode},"payload":{"ok":true}}""".toByteArray())
            peer.frame(2, PacketCodec.encode(Packet(10, LocalContract.EVENT, 0, 909, Value.Text("event"))))
            val fragmented = PacketCodec.encode(first.copy(command = LocalContract.REPLY))
            peer.frame(2, fragmented.copyOfRange(0, 6), false)
            peer.frame(9, byteArrayOf(7))
            peer.frame(0, fragmented.copyOfRange(6, fragmented.size))
            peer.request()
        }.use { server ->
            Network(LoopbackWss(trust, server.port)).use { client ->
                client.start()
                val first = client.request(41, Value.Text("binary synthetic"))
                val second = client.request(42)
                check(second.get(2, TimeUnit.SECONDS).body == LocalContract.fields("ok" to Value.Bool(true)))
                check(first.get(2, TimeUnit.SECONDS).body == Value.Text("binary synthetic"))
                check(client.pollEvent()?.body == Value.Text("event"))
                client.ping().get(2, TimeUnit.SECONDS)
            }
        }
    }

    test("QR confirmation obtains token only, logout clears it, no secrets or post-exit activity") {
        val operations = CopyOnWriteArrayList<Int>()
        val logs = CopyOnWriteArrayList<LogEntry>()
        Fixture(directory) { it.serveQr(operations = operations) }.use { server ->
            val network = Network(LoopbackWss(trust, server.port), ProtocolLog { logs.add(it) })
            QrSession(network).use { session ->
                network.start()
                val state = session.login {
                    check(it.displayPayload == "synthetic-display-marker")
                    check("marker" !in it.toString())
                }
                check(state == AuthState.AUTHORIZED && session.hasSession())
                check(operations.toList() == listOf(901, 902, 902, 903))
                session.logout()
                check(session.state == AuthState.CLOSED && !session.hasSession())
                check(network.request(77).isCompletedExceptionally && network.ping().isCompletedExceptionally)
                until { server.disconnected.get() == 1 }
                check(server.connections.get() == 1 && operations.toList() == listOf(901, 902, 902, 903, 908))
                check(logs.isNotEmpty() && logs.none { "marker" in it.toString() })
            }
        }
    }

    for ((value, expected) in listOf(
        "expired" to AuthState.EXPIRED,
        "denied" to AuthState.DENIED,
        "passwordRequired" to AuthState.PASSWORD_REQUIRED
    )) {
        test("QR server status $value") {
            Fixture(directory) { it.serveQr(value) }.use { server ->
                val client = Network(LoopbackWss(trust, server.port))
                QrSession(client).use {
                    client.start()
                    check(it.login {} == expected && !it.hasSession())
                }
            }
        }
    }

    test("local QR deadline limits waiting and polling") {
        val operations = CopyOnWriteArrayList<Int>()
        Fixture(directory) { it.serveQr("waiting", ttlMs = 80, pollMs = 200, operations = operations) }.use { server ->
            val client = Network(LoopbackWss(trust, server.port))
            QrSession(client).use {
                client.start()
                check(it.login {} == AuthState.EXPIRED && !it.hasSession())
                check(operations == listOf(901))
            }
        }
    }

    test("cancel authorization while poll is pending") {
        val polling = CountDownLatch(1)
        Fixture(directory) { peer ->
            peer.issue(peer.request())
            check(peer.request().opcode == LocalContract.QR_POLL)
            polling.countDown()
            peer.request()
        }.use { server ->
            val client = Network(LoopbackWss(trust, server.port))
            QrSession(client).use {
                client.start()
                val worker = Executors.newSingleThreadExecutor()
                try {
                    val result = worker.submit<AuthState> { it.login {} }
                    check(polling.await(2, TimeUnit.SECONDS))
                    it.cancel()
                    check(result.get(1, TimeUnit.SECONDS) == AuthState.CANCELLED && !it.hasSession())
                } finally { worker.shutdownNow() }
            }
        }
    }

    test("request timeout and explicit cancellation leave link usable") {
        val received = CountDownLatch(1)
        Fixture(directory) { peer ->
            peer.request()
            val cancelled = peer.request()
            received.countDown()
            val later = peer.request()
            peer.reply(cancelled)
            peer.reply(later)
            peer.request()
        }.use { server ->
            Network(LoopbackWss(trust, server.port)).use { client ->
                client.start()
                val timed = client.request(40, timeoutMs = 100)
                val failure = runCatching { timed.get(2, TimeUnit.SECONDS) }.exceptionOrNull()?.cause
                check((failure as? ExchangeException)?.result == ExchangeResult.TIMEOUT)
                val cancelled = client.request(41)
                check(received.await(2, TimeUnit.SECONDS) && cancelled.cancel(false))
                check(client.request(42).get(2, TimeUnit.SECONDS).opcode == 42)
                check(client.pollEvent() == null && client.state == ConnectionState.OPEN)
            }
        }
    }

    val compressed = PacketCodec.encode(Packet(10, LocalContract.EVENT, 0, 909, Value.Nil)).apply { this[6] = 1 }
    for ((label, frames, problem) in listOf(
        Triple("binary fragmented size", listOf(2 to ByteArray(40_000), 0 to ByteArray(30_000)), NetworkProblem.SIZE),
        Triple("text fragmented UTF-8 size", listOf(1 to "я".repeat(20_000).toByteArray(),
            0 to "я".repeat(20_000).toByteArray()), NetworkProblem.SIZE),
        Triple("invalid binary packet", listOf(2 to byteArrayOf(10)), NetworkProblem.FORMAT),
        Triple("invalid JSON", listOf(1 to "{malformed".toByteArray()), NetworkProblem.FORMAT),
        Triple("compressed packet", listOf(2 to compressed), NetworkProblem.COMPRESSION)
    )) {
        test("controlled termination: $label") {
            Fixture(directory) { peer ->
                peer.request()
                frames.forEachIndexed { index, (op, data) -> peer.frame(op, data, index == frames.lastIndex) }
                peer.request()
            }.use { server ->
                Network(LoopbackWss(trust, server.port)).use { client ->
                    client.start()
                    val request = client.request(78)
                    until { client.failure == problem && request.isCompletedExceptionally }
                    until { server.disconnected.get() == 1 }
                    check(server.connections.get() == 1)
                }
            }
        }
    }

    test("unfinished binary fragmentation expires and closes the socket") {
        Fixture(directory) { peer ->
            peer.request()
            peer.frame(2, byteArrayOf(10), false)
            peer.request()
        }.use { server ->
            Network(LoopbackWss(trust, server.port, timeout = 700)).use { client ->
                client.start()
                val pending = client.request(78)
                until { client.failure == NetworkProblem.TIMEOUT && pending.isCompletedExceptionally }
                until { server.disconnected.get() == 1 }
            }
        }
    }

    for (certificate in listOf("other", "wrong-name")) {
        test("TLS failure: $certificate") {
            Fixture(directory, certificate).use { server ->
                Network(LoopbackWss(trust, server.port)).use { client ->
                    val failure = runCatching { client.start() }.exceptionOrNull() as? NetworkFailure
                    check(failure?.problem == NetworkProblem.TLS)
                }
            }
        }
    }

    test("unexpected disconnect clears an authorized token and cancels requests") {
        Fixture(directory) { peer ->
            peer.issue(peer.request())
            peer.reply(peer.request(), LocalContract.fields("status" to Value.Text("confirmed")))
            peer.reply(peer.request(), LocalContract.fields("status" to Value.Text("authorized"), "token" to Value.Text("synthetic")))
            peer.request()
        }.use { server ->
            val client = Network(LoopbackWss(trust, server.port))
            QrSession(client).use {
                client.start()
                check(it.login {} == AuthState.AUTHORIZED)
                val pending = client.request(76)
                until { it.state == AuthState.FAILED && pending.isCompletedExceptionally }
                check(!it.hasSession() && client.state == ConnectionState.FAILED && server.connections.get() == 1)
            }
        }
    }

    until { Thread.getAllStackTraces().keys.none {
        it.isAlive && (it.name.startsWith("mica-net-") || it.name == "mica-protocol-deadline")
    } }
    println("TOTAL integration passed=$passed")
}
