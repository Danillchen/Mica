package mica.network

import mica.protocol.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

enum class ConnectionState { NEW, CONNECTING, OPEN, FAILED, CLOSED }

internal interface SessionContract {
    val version: Int
    val requestCommand: Int
    val firstSequence: Int get() = 0
    val openOpcode: Int
    fun openingBody(): Value
    fun isOpenReply(packet: Packet): Boolean
    fun dispatch(packet: Packet, exchange: Exchange): ExchangeResult
    val authorization: AuthorizationContract
}

internal object LocalContract : SessionContract {
    const val VERSION = 10
    const val REQUEST = 0
    const val REPLY = 1
    const val EVENT = 2
    const val OPEN = 900
    const val QR_BEGIN = 901
    const val QR_POLL = 902
    const val QR_COMPLETE = 903
    const val END = 908
    override val version get() = VERSION
    override val requestCommand get() = REQUEST
    override val openOpcode get() = OPEN
    override val authorization get() = LocalAuthorization

    override fun openingBody(): Value = Value.Nil

    override fun isOpenReply(packet: Packet): Boolean =
        (packet.body as? Value.Object)?.fields?.get("status") == Value.Text("ready")

    override fun dispatch(packet: Packet, exchange: Exchange): ExchangeResult = when (packet.command) {
        REPLY -> exchange.reply(packet)
        EVENT -> exchange.event(packet)
        else -> throw NetworkFailure(NetworkProblem.FORMAT)
    }

    fun fields(vararg items: Pair<String, Value>) = Value.Object(mapOf(*items))
}

class Network internal constructor(
    private val wire: WireTransport,
    log: ProtocolLog,
    private val contract: SessionContract,
    private val diagnostic: (String) -> Unit = ::println
) : AutoCloseable {
    private val exchange = Exchange(log, contract.firstSequence)
    private data class Status(val state: ConnectionState, val failure: NetworkProblem? = null)
    private val initial = Status(ConnectionState.NEW)
    private val connecting = Status(ConnectionState.CONNECTING)
    private val stateRef = AtomicReference(initial)
    private val terminated = CompletableFuture<Unit>()
    val state: ConnectionState get() = stateRef.get().state
    @Volatile var transportEstablished = false
        private set
    val failure: NetworkProblem? get() = stateRef.get().failure

    fun onTermination(action: () -> Unit) { terminated.thenRun(action) }

    internal val authorization get() = contract.authorization

    fun start() {
        check(stateRef.compareAndSet(initial, connecting))
        trace("STATE CONNECTING")
        try {
            wire.connect(object : TransportListener {
                override fun binary(bytes: ByteArray) = receive {
                    if (wire is KolibriTransport) PacketCodec.decodeNormalized(bytes)
                    else PacketCodec.decode(bytes)
                }
                override fun text(value: String) = receive { PacketCodec.decodeText(value) }
                override fun failed(problem: NetworkProblem) { stop(problem) }
            })
            transportEstablished = true
            trace("SESSION_INIT START")
            val opened = transmit(contract.openOpcode, contract.openingBody(), 10_000).get(11, TimeUnit.SECONDS)
            if (!contract.isOpenReply(opened)) throw NetworkFailure(NetworkProblem.FORMAT)
            check(stateRef.compareAndSet(connecting, Status(ConnectionState.OPEN)))
            trace("SESSION_INIT OK")
            trace("STATE OPEN")
        } catch (error: Exception) {
            val underlying = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
            val transportError = underlying.filterIsInstance<NetworkFailure>().firstOrNull()
            val issue = transportError?.problem ?: failure ?: when {
                underlying.any { it is java.util.concurrent.TimeoutException ||
                    it is ExchangeException && it.result == ExchangeResult.TIMEOUT } -> NetworkProblem.TIMEOUT
                else -> NetworkProblem.TRANSPORT
            }
            stop(issue)
            throw transportError ?: NetworkFailure(issue)
        }
    }

    fun request(opcode: Int, body: Value = Value.Nil, timeoutMs: Long = 1500): CompletableFuture<Packet> {
        if (state != ConnectionState.OPEN) return failedRequest(NetworkFailure(failure ?: NetworkProblem.CLOSED))
        return transmit(opcode, body, timeoutMs)
    }

    fun pollEvent(): Packet? = exchange.pollEvent()
    fun ping(): CompletableFuture<Unit> = wire.ping()

    private fun transmit(opcode: Int, body: Value, timeoutMs: Long): CompletableFuture<Packet> {
        val ticket = exchange.begin(contract.version, contract.requestCommand, opcode, body, timeoutMs)
        trace("TX opcode=$opcode cmd=${ticket.packet.command} seq=${ticket.packet.sequence}")
        val sending = try {
            wire.send(PacketCodec.encode(ticket.packet))
        } catch (error: Exception) {
            ticket.response.cancel(false)
            return failedRequest(error)
        }
        val result = CompletableFuture<Packet>()
        ticket.response.whenComplete { reply, error ->
            if (error == null) result.complete(reply)
            else if (result.completeExceptionally(error)) sending.cancel(false)
        }
        // A correlated reply may already exist when a peer closes immediately after replying.
        sending.whenComplete { _, error ->
            if (error != null && result.completeExceptionally(error)) ticket.response.cancel(false)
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
            trace("RX opcode=${packet.opcode} cmd=${packet.command} seq=${packet.sequence}")
            if (packet.version != contract.version) throw NetworkFailure(NetworkProblem.FORMAT)
            val result = contract.dispatch(packet, exchange)
            trace("KOTLIN.DISPATCH.$result")
            if (result == ExchangeResult.CAPACITY) throw NetworkFailure(NetworkProblem.CAPACITY)
            if (result == ExchangeResult.WRONG_OPCODE) throw NetworkFailure(NetworkProblem.FORMAT)
        } catch (error: PacketException) {
            trace("PROTOCOL DECODE_ERROR ${error.problem}")
            stop(category(error.problem))
        } catch (error: NetworkFailure) {
            trace("PROTOCOL DISPATCH_ERROR ${error.problem}")
            stop(error.problem)
        }
    }

    private fun trace(message: String) { runCatching { diagnostic(message) } }

    private fun stop(problem: NetworkProblem) {
        val previous = stateRef.getAndUpdate {
            if (it.state == ConnectionState.CLOSED || it.state == ConnectionState.FAILED) it
            else Status(ConnectionState.FAILED, problem)
        }
        if (previous.state == ConnectionState.CLOSED || previous.state == ConnectionState.FAILED) return
        trace("STATE FAILED category=$problem")
        try {
            exchange.close()
        } finally {
            try { wire.abort(problem) } finally { terminated.complete(Unit) }
        }
    }

    override fun close() {
        if (stateRef.getAndUpdate { it.copy(state = ConnectionState.CLOSED) }.state == ConnectionState.CLOSED) return
        trace("STATE CLOSED")
        try {
            exchange.close()
        } finally {
            try { wire.close() } finally { terminated.complete(Unit) }
        }
    }
}
