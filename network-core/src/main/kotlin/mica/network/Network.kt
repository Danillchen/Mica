package mica.network

import mica.protocol.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

enum class ConnectionState { NEW, CONNECTING, OPEN, FAILED, CLOSED }

internal object LocalContract {
    const val VERSION = 10
    const val REQUEST = 0
    const val REPLY = 1
    const val EVENT = 2
    const val OPEN = 900
    const val QR_BEGIN = 901
    const val QR_POLL = 902
    const val QR_COMPLETE = 903
    const val END = 908
    fun fields(vararg items: Pair<String, Value>) = Value.Object(mapOf(*items))
}

class Network(private val wire: WireTransport, log: ProtocolLog = ProtocolLog {}) : AutoCloseable {
    private val exchange = Exchange(log)
    private val stateRef = AtomicReference(ConnectionState.NEW)
    private val terminated = CompletableFuture<Unit>()
    val state: ConnectionState get() = stateRef.get()
    @Volatile var failure: NetworkProblem? = null
        private set

    fun onTermination(action: () -> Unit) { terminated.thenRun(action) }

    fun start() {
        check(stateRef.compareAndSet(ConnectionState.NEW, ConnectionState.CONNECTING))
        try {
            wire.connect(object : TransportListener {
                override fun binary(bytes: ByteArray) = receive { PacketCodec.decode(bytes) }
                override fun text(value: String) = receive { PacketCodec.decodeText(value) }
                override fun failed(problem: NetworkProblem) { stop(problem) }
            })
            val opened = transmit(LocalContract.OPEN, Value.Nil, 1500).get(2, TimeUnit.SECONDS)
            val ready = (opened.body as? Value.Object)?.fields?.get("status")
            if (ready != Value.Text("ready")) throw NetworkFailure(NetworkProblem.FORMAT)
            check(stateRef.compareAndSet(ConnectionState.CONNECTING, ConnectionState.OPEN))
        } catch (error: Exception) {
            val issue = (error as? NetworkFailure)?.problem ?: failure ?: NetworkProblem.TRANSPORT
            stop(issue)
            throw NetworkFailure(issue)
        }
    }

    fun request(opcode: Int, body: Value = Value.Nil, timeoutMs: Long = 1500): CompletableFuture<Packet> {
        if (state != ConnectionState.OPEN) return CompletableFuture.failedFuture(NetworkFailure(failure ?: NetworkProblem.CLOSED))
        return transmit(opcode, body, timeoutMs)
    }

    fun pollEvent(): Packet? = exchange.pollEvent()
    fun ping(): CompletableFuture<Unit> = wire.ping()

    private fun transmit(opcode: Int, body: Value, timeoutMs: Long): CompletableFuture<Packet> {
        val ticket = exchange.begin(LocalContract.VERSION, LocalContract.REQUEST, opcode, body, timeoutMs)
        val sending = try {
            wire.send(PacketCodec.encode(ticket.packet))
        } catch (error: Exception) {
            ticket.response.cancel(false)
            return CompletableFuture.failedFuture(error)
        }
        val result = CompletableFuture<Packet>()
        sending.whenComplete { _, error ->
            if (error != null && result.completeExceptionally(error)) ticket.response.cancel(false)
        }
        ticket.response.whenComplete { reply, error ->
            if (error == null) result.complete(reply)
            else if (result.completeExceptionally(error)) sending.cancel(false)
        }
        result.whenComplete { _, _ ->
            if (result.isCancelled) {
                sending.cancel(false)
                ticket.response.cancel(false)
            }
        }
        return result
    }

    private fun receive(decode: () -> Packet) {
        if (state in setOf(ConnectionState.CLOSED, ConnectionState.FAILED)) return
        try {
            val packet = decode()
            if (packet.version != LocalContract.VERSION) throw NetworkFailure(NetworkProblem.FORMAT)
            val result = when (packet.command) {
                LocalContract.REPLY -> exchange.reply(packet)
                LocalContract.EVENT -> exchange.event(packet)
                else -> throw NetworkFailure(NetworkProblem.FORMAT)
            }
            if (result == ExchangeResult.CAPACITY) throw NetworkFailure(NetworkProblem.CAPACITY)
            if (result == ExchangeResult.WRONG_OPCODE) throw NetworkFailure(NetworkProblem.FORMAT)
        } catch (error: PacketException) {
            stop(category(error.problem))
        } catch (error: NetworkFailure) {
            stop(error.problem)
        }
    }

    private fun stop(problem: NetworkProblem) {
        val previous = stateRef.getAndUpdate {
            if (it == ConnectionState.CLOSED) ConnectionState.CLOSED else ConnectionState.FAILED
        }
        if (previous == ConnectionState.CLOSED || previous == ConnectionState.FAILED) return
        failure = problem
        exchange.close()
        terminated.complete(Unit)
        wire.abort(problem)
    }

    override fun close() {
        if (stateRef.getAndSet(ConnectionState.CLOSED) == ConnectionState.CLOSED) return
        exchange.close()
        terminated.complete(Unit)
        wire.close()
    }
}
