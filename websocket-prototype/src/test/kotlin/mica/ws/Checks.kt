package mica.ws

import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

private fun <T> CompletableFuture<T>.await(): T = get(6, TimeUnit.SECONDS)

private fun expect(failure: Failure, action: () -> Unit) {
    val error = runCatching(action).exceptionOrNull()
    val category = generateSequence(error) { it.cause }.filterIsInstance<WireFailure>().firstOrNull()?.category
    check(category == failure) { "Expected $failure, got $category (${error?.javaClass?.simpleName})" }
}

private fun until(predicate: () -> Boolean) {
    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
    while (!predicate()) {
        check(System.nanoTime() < end) { "State transition timed out" }
        Thread.sleep(5)
    }
}

fun main(args: Array<String>) {
    val directory = Path.of(args.single())
    val trust = TestTrust.client(directory.resolve("trust.p12"))
    var failures = 0
    var passes = 0
    fun test(name: String, action: () -> Unit) {
        try {
            action()
            passes++
            println("PASS $name")
        } catch (error: Throwable) {
            failures++
            println("FAIL $name: ${error.javaClass.simpleName} ${error.message}")
            error.printStackTrace()
        }
    }

    fun rejects(name: String, failure: Failure, raw: String) {
        test(name) {
            Fixture(directory) { peer, _ -> peer.read(); peer.raw(raw); peer.read() }.use { server ->
                Client(trust, server.port).use { client ->
                    client.start().await()
                    expect(failure) { client.request(Op.CHATS).await() }
                    until { client.state == State.FAILED }
                    check(server.accepted.get() == 1)
                }
            }
        }
    }

    test("WSS, QR states, ping/pong, chats, history, send, event and exit") {
        val close = AtomicBoolean()
        Fixture(directory) { peer, _ ->
            try { peer.serve() } finally { close.set(peer.receivedClose) }
        }.use { server ->
            val client = Client(trust, server.port)
            Session(client).use { session ->
                session.start().await()
                session.ping().await()
                session.beginQr { check(it.displayText == "MICA-TEST-QR") }
                check(!session.checkConfirmation())
                check(session.checkConfirmation() && session.authState == AuthState.AUTHORIZED)
                check(session.chats().await().payload.get("chat").asString == "synthetic-chat")
                check(session.history().await().payload.get("text").asString == "synthetic history")
                check(session.send("synthetic test").await().payload.get("status").asString == "accepted")
                check(session.event(500)?.payload?.get("text")?.asString == "synthetic reply")
                session.end()
                check(session.authState == AuthState.ENDED && client.state == State.STOPPED)
            }
            until { server.disconnected.get() == 1 }
            check(close.get() && server.accepted.get() == 1)
        }
    }

    for (certificate in listOf("other", "wrong-name")) {
        test("TLS rejects $certificate") {
            Fixture(directory, certificate).use { server ->
                Client(trust, server.port).use { client ->
                    expect(Failure.TLS) { client.start().await() }
                    check(server.accepted.get() == 1)
                }
            }
        }
    }

    test("strict JSON round-trip, unicode and duplicate-key rejection") {
        val model = Envelope(Command.REQUEST, 7, Op.SEND, fields("text" to "Мика 😀"))
        check(Wire.decode(Wire.encode(model)) == model)
        expect(Failure.JSON) { Wire.decode("""{"ver":1,"ver":1}""") }
        expect(Failure.JSON) { Wire.decode("""{"ver":1,"cmd":"0","seq":1,"opcode":900,"payload":{}}""") }
    }

    test("fragmented JSON with interleaved server ping") {
        Fixture(directory) { peer, _ ->
            val request = peer.read()
            val json = Wire.encode(Envelope(Command.REPLY, request.seq, request.op, fields("text" to "Мика")))
            peer.frame(1, json.take(10).toByteArray(), false)
            peer.frame(9, byteArrayOf(9))
            peer.frame(0, json.drop(10).toByteArray())
            val (code, body) = peer.receive()
            check(code == 10 && body.contentEquals(byteArrayOf(9)))
            peer.read()
        }.use { server ->
            Client(trust, server.port).use { client ->
                client.start().await()
                check(client.request(Op.CHATS).await().payload.get("text").asString == "Мика")
            }
        }
    }

    test("out-of-order response correlation and event") {
        Fixture(directory) { peer, _ ->
            val first = peer.read()
            val second = peer.read()
            peer.reply(second, "which" to "second")
            peer.event("interleaved")
            peer.reply(first, "which" to "first")
            peer.read()
        }.use { server ->
            Client(trust, server.port).use { client ->
                client.start().await()
                val first = client.request(Op.CHATS)
                val second = client.request(Op.HISTORY)
                check(second.await().payload.get("which").asString == "second")
                check(first.await().payload.get("which").asString == "first")
                check(client.event(500)?.payload?.get("text")?.asString == "interleaved")
            }
        }
    }

    rejects("malformed JSON", Failure.JSON, "{broken")
    rejects("message size", Failure.SIZE, "x".repeat(Wire.MAX_BYTES + 1))
    rejects("nesting depth", Failure.SIZE, "[".repeat(20) + "0" + "]".repeat(20))
    rejects("string length", Failure.SIZE, "\"" + "x".repeat(Wire.MAX_STRING + 1) + "\"")
    rejects("array length", Failure.SIZE, List(Wire.MAX_ELEMENTS + 1) { "0" }.joinToString(",", "[", "]"))

    test("fragmented aggregate byte limit") {
        Fixture(directory) { peer, _ ->
            peer.read()
            val bytes = "ы".repeat(20_000).toByteArray()
            peer.frame(1, bytes, false)
            peer.frame(0, bytes)
            peer.read()
        }.use { server ->
            Client(trust, server.port).use { client ->
                client.start().await()
                expect(Failure.SIZE) { client.request(Op.CHATS).await() }
            }
        }
    }

    test("pending limit and shutdown cancellation") {
        Fixture(directory) { peer, _ -> while (true) peer.read() }.use { server ->
            Client(trust, server.port).use { client ->
                client.start().await()
                val pending = List(16) { client.request(Op.CHATS) }
                expect(Failure.CAPACITY) { client.request(Op.CHATS).await() }
                client.close()
                pending.forEach { expect(Failure.STOPPED) { it.await() } }
                until { server.disconnected.get() == 1 }
                check(server.accepted.get() == 1 && client.state == State.STOPPED)
            }
        }
    }

    test("event queue limit") {
        Fixture(directory) { peer, _ ->
            peer.read()
            repeat(65) { peer.event("queued") }
            peer.read()
        }.use { server ->
            Client(trust, server.port).use { client ->
                client.start().await()
                expect(Failure.CAPACITY) { client.request(Op.CHATS).await() }
                check(List(64) { client.event(0) }.all { it != null } && client.event(0) == null)
            }
        }
    }

    test("request timeout") {
        Fixture(directory) { peer, _ -> while (true) peer.read() }.use { server ->
            Client(trust, server.port, timeoutMs = 450).use { client ->
                client.start().await()
                expect(Failure.TIMEOUT) { client.request(Op.CHATS).await() }
            }
        }
    }

    test("fragment timeout without a pending request") {
        val trigger = CountDownLatch(1)
        Fixture(directory) { peer, _ ->
            check(trigger.await(2, TimeUnit.SECONDS))
            peer.frame(1, byteArrayOf(123), false)
            peer.read()
        }.use { server ->
            Client(trust, server.port, timeoutMs = 450, retryMs = 500).use { client ->
                client.start().await()
                trigger.countDown()
                until { client.lastFailure == Failure.TIMEOUT }
            }
        }
    }

    test("individual cancellation and ignored late reply") {
        Fixture(directory) { peer, _ ->
            val first = peer.read()
            peer.event("seen")
            val second = peer.read()
            peer.reply(first)
            peer.reply(second, "which" to "next")
            peer.read()
        }.use { server ->
            Client(trust, server.port).use { client ->
                client.start().await()
                val first = client.request(Op.CHATS)
                check(client.event(500) != null && first.cancel(false))
                check(client.request(Op.HISTORY).await().payload.get("which").asString == "next" && first.isCancelled)
            }
        }
    }

    test("reconnect resumes synthetic session and never replays ambiguous send") {
        val sends = AtomicInteger()
        Fixture(directory) { peer, index ->
            if (index == 1) {
                peer.reply(peer.read(), "attempt" to "local", "display" to "placeholder")
                peer.reply(peer.read(), "status" to "authorized")
                check(peer.read().op == Op.SEND)
                sends.incrementAndGet()
            } else {
                val resume = peer.read()
                check(resume.op == Op.RESUME)
                peer.reply(resume)
                val chats = peer.read()
                check(chats.op == Op.CHATS)
                peer.reply(chats)
                peer.read()
            }
        }.use { server ->
            val client = Client(trust, server.port)
            Session(client).use { session ->
                session.start().await()
                session.beginQr {}
                check(session.checkConfirmation())
                expect(Failure.TRANSPORT) { session.send("ambiguous").await() }
                until { server.accepted.get() == 2 && client.state == State.ACTIVE }
                session.chats().await()
                check(sends.get() == 1)
            }
        }
    }

    test("retry limit and cancelling reconnect") {
        Fixture(directory) { _, _ -> }.use { server ->
            Client(trust, server.port, retryMs = 30).use { client ->
                client.start().await()
                until { server.disconnected.get() == 3 && client.state == State.FAILED }
                Thread.sleep(150)
                check(server.accepted.get() == 3)
            }
        }
        Fixture(directory) { _, _ -> }.use { server ->
            Client(trust, server.port, retryMs = 350).use { client ->
                client.start().await()
                until { client.state == State.RECONNECTING }
                client.close()
                Thread.sleep(450)
                check(server.accepted.get() == 1 && client.state == State.STOPPED)
            }
        }
        check(Thread.getAllStackTraces().keys.none { it.isAlive && it.name.startsWith("mica-wss-") })
    }

    test("logs contain metadata only") {
        val entries = ConcurrentLinkedQueue<Entry>()
        Fixture(directory).use { server ->
            Client(trust, server.port, log = { entries.add(it) }).use { client ->
                client.start().await()
                client.request(Op.QR_START).await()
                client.request(Op.SEND, fields("text" to "SYNTHETIC-NO-LOG")).await()
                check(entries.any { it.op == Op.SEND })
                check(entries.none {
                    listOf("SYNTHETIC-NO-LOG", "synthetic-attempt", "MICA-TEST-QR").any { secret -> secret in it.toString() }
                })
            }
        }
    }
    println("TOTAL passed=$passes failed=$failures")
    check(failures == 0)
}
