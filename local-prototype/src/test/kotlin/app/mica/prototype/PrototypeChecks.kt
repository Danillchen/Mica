package app.mica.prototype

import app.mica.prototype.connection.*
import app.mica.prototype.diagnostics.*
import app.mica.prototype.protocol.*
import app.mica.prototype.session.TestSession
import app.mica.prototype.transport.TestTls
import java.nio.file.Path
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger

private fun <T> CompletableFuture<T>.getChecked(): T = get(5, TimeUnit.SECONDS)

private fun expectFailure(result: CompletableFuture<*>, outcome: Outcome) {
    val error = runCatching { result.getChecked() }.exceptionOrNull()
    check((error?.cause as? ConnectionFailure)?.outcome == outcome) { "Expected $outcome, got $error" }
}

fun eventually(timeoutMillis: Long = 3_000, predicate: () -> Boolean) {
    val stop = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
    while (!predicate()) {
        check(System.nanoTime() < stop) { "Condition did not become true" }
        Thread.sleep(5)
    }
}

fun main(args: Array<String>) {
    val directory = Path.of(args.single())
    val trust = TestTls.client(directory.resolve("trust.p12"), "changeit".toCharArray())
    var passed = 0
    var failed = 0

    fun test(name: String, expected: String, run: () -> Unit) {
        try {
            run()
            passed++
            println("PASS | $name | expected: $expected | actual: $expected")
        } catch (error: Throwable) {
            failed++
            println("FAIL | $name | expected: $expected | actual: ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    fun malformed(name: String, magic: Int = FrameCodec.MAGIC, flags: Int = 0, size: Int, bytes: ByteArray) {
        test(name, "protocol failure and a single connection") {
            LoopbackServer(directory, { peer, _ ->
                peer.read()
                peer.output.apply {
                    writeInt(magic)
                    writeByte(1)
                    writeByte(Kind.REPLY.wire)
                    writeByte(Operation.CHATS.wire)
                    writeByte(flags)
                    writeInt(2)
                    writeInt(size)
                    write(bytes)
                    flush()
                }
            }).use { server ->
                ConnectionManager(trust, server.port).use { client ->
                    client.start().getChecked()
                    expectFailure(client.request(Operation.CHATS), Outcome.PROTOCOL)
                    check(client.lastFailure == Outcome.PROTOCOL && server.accepted.get() == 1)
                }
            }
        }
    }

    test("session round trip", "list, history, send, event, read and logout acknowledged") {
        LoopbackServer(directory).use { server ->
            TestSession(ConnectionManager(trust, server.port)).use { client ->
                client.start().getChecked()
                check(client.chats().getChecked() == "chat-1")
                check(client.history().getChecked() == "synthetic history")
                check(client.send("sample").getChecked() == "accepted")
                check(client.nextMessage(500) == "synthetic event")
                check(client.markRead().getChecked() == "ok")
                check(client.end() == "ok")
            }
            eventually { server.closedConnections.get() == 1 }
            check(server.accepted.get() == 1)
        }
    }

    test("untrusted certificate", "TLS failure without retry") {
        LoopbackServer(directory, certificate = "other").use { server ->
            ConnectionManager(trust, server.port).use { client ->
                expectFailure(client.start(), Outcome.TLS)
                check(server.accepted.get() == 1)
            }
        }
    }

    test("hostname verification", "trusted certificate rejected for the IP address without IP SAN") {
        LoopbackServer(directory).use { server ->
            ConnectionManager(trust, server.port, "127.0.0.1").use { client ->
                expectFailure(client.start(), Outcome.TLS)
                check(server.accepted.get() == 1)
            }
        }
    }

    malformed("invalid magic", magic = 0, size = 0, bytes = byteArrayOf())
    malformed("oversized frame", size = FrameCodec.MAX_FRAME, bytes = byteArrayOf())
    malformed("invalid UTF-8", size = 2, bytes = byteArrayOf(0xc3.toByte(), 0x28))
    malformed("unsupported compression flag", flags = 1, size = 0, bytes = byteArrayOf())

    test("request capacity", "17th pending request rejected, first 16 cancelled by shutdown") {
        LoopbackServer(directory, { peer, _ -> repeat(16) { peer.read() }; peer.read() }).use { server ->
            ConnectionManager(trust, server.port, requestTimeout = 4_000).use { client ->
                client.start().getChecked()
                val requests = List(16) { client.request(Operation.CHATS) }
                expectFailure(client.request(Operation.CHATS), Outcome.CAPACITY)
                client.close()
                requests.forEach { expectFailure(it, Outcome.STOPPED) }
                eventually { server.closedConnections.get() == 1 }
                check(client.state == State.STOPPED && server.accepted.get() == 1)
            }
        }
    }

    test("event capacity", "65th event rejected, connection stopped with CAPACITY") {
        LoopbackServer(directory, { peer, _ -> repeat(65) { peer.event("event") }; peer.read() }).use { server ->
            ConnectionManager(trust, server.port).use { client ->
                client.start().getChecked()
                eventually { client.lastFailure == Outcome.CAPACITY }
                check((1..64).all { client.nextEvent(0) == "event" })
                check(client.nextEvent(0) == null && server.accepted.get() == 1)
            }
        }
    }

    test("out-of-order replies", "reverse arrival matched by ID and interleaved event received") {
        LoopbackServer(directory, { peer, _ ->
            val first = peer.read()
            val second = peer.read()
            peer.reply(second, "second")
            peer.event("interleaved")
            peer.reply(first, "first")
            peer.read()
        }).use { server ->
            ConnectionManager(trust, server.port).use { client ->
                client.start().getChecked()
                val first = client.request(Operation.CHATS)
                val second = client.request(Operation.CHATS)
                check(second.getChecked() == "second" && first.getChecked() == "first")
                check(client.nextEvent(500) == "interleaved")
            }
        }
    }

    test("request timeout", "waiting request fails with TIMEOUT") {
        LoopbackServer(directory, { peer, _ -> peer.read(); peer.read() }).use { server ->
            ConnectionManager(trust, server.port, requestTimeout = 150).use { client ->
                client.start().getChecked()
                expectFailure(client.request(Operation.CHATS), Outcome.TIMEOUT)
            }
        }
    }

    test("TLS handshake timeout", "silent endpoint consumes at most three connection attempts") {
        val listener = java.net.ServerSocket(0, 8, TestTls.loopback)
        listener.use {
            ConnectionManager(trust, listener.localPort, connectTimeout = 100, retryDelay = 10).use { client ->
                expectFailure(client.start(), Outcome.TIMEOUT)
                listener.soTimeout = 250
                repeat(3) { listener.accept().close() }
                check(runCatching { listener.accept().close() }.exceptionOrNull() is java.net.SocketTimeoutException)
            }
        }
    }

    test("individual cancellation", "cancelled future stays cancelled and session handles a later request") {
        LoopbackServer(directory, { peer, _ ->
            val first = peer.read()
            peer.event("received")
            val second = peer.read()
            peer.reply(first, "late")
            peer.reply(second, "next")
            peer.read()
        }).use { server ->
            ConnectionManager(trust, server.port).use { client ->
                client.start().getChecked()
                val first = client.request(Operation.CHATS)
                check(client.nextEvent(500) == "received")
                check(first.cancel(false))
                check(client.request(Operation.HISTORY).getChecked() == "next" && first.isCancelled)
            }
        }
    }

    test("disconnect and recovery", "session reopens once and ambiguous SEND is never replayed") {
        val sends = AtomicInteger()
        LoopbackServer(directory, { peer, index ->
            if (index == 1) {
                check(peer.read().operation == Operation.SEND)
                sends.incrementAndGet()
            } else {
                val next = peer.read()
                if (next.operation == Operation.SEND) sends.incrementAndGet()
                check(next.operation == Operation.CHATS)
                peer.reply(next, "restored")
                peer.read()
            }
        }).use { server ->
            ConnectionManager(trust, server.port).use { client ->
                client.start().getChecked()
                expectFailure(client.request(Operation.SEND, "synthetic"), Outcome.TRANSPORT)
                eventually { server.accepted.get() == 2 && client.state == State.ACTIVE }
                check(client.request(Operation.CHATS).getChecked() == "restored")
                check(sends.get() == 1)
            }
        }
    }

    test("retry limit", "initial connection plus exactly two retries") {
        LoopbackServer(directory, { _, _ -> }).use { server ->
            ConnectionManager(trust, server.port, retryDelay = 10).use { client ->
                client.start().getChecked()
                eventually { server.accepted.get() == 3 && client.state == State.ERROR }
                Thread.sleep(100)
                check(server.accepted.get() == 3)
            }
        }
    }

    test("cancel reconnect and stop", "shutdown interrupts delay, no second connection or live workers") {
        LoopbackServer(directory, { _, _ -> }).use { server ->
            ConnectionManager(trust, server.port, retryDelay = 500).use { client ->
                client.start().getChecked()
                eventually { client.state == State.RECONNECTING }
                client.close()
                Thread.sleep(600)
                check(server.accepted.get() == 1 && client.state == State.STOPPED)
                check(Thread.getAllStackTraces().keys.none {
                    it.isAlive && it.name in setOf("mica-reader", "mica-writer", "mica-timeout")
                })
            }
        }
    }

    test("metadata logging", "session payload absent from log entries") {
        val entries = ConcurrentLinkedQueue<LogEntry>()
        LoopbackServer(directory).use { server ->
            ConnectionManager(trust, server.port, log = OperationLog { entries.add(it) }).use { client ->
                client.start().getChecked()
                client.request(Operation.SEND, "DO-NOT-LOG-SYNTHETIC").getChecked()
                check(entries.any { it.operation == Operation.SEND && it.outcome == Outcome.OK })
                check(entries.none { "DO-NOT-LOG-SYNTHETIC" in it.toString() })
            }
        }
    }

    println("TOTAL passed=$passed failed=$failed")
    check(failed == 0)
}
