package mica.protocol

import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

enum class ExchangeResult { MATCHED, LATE_OR_UNKNOWN, WRONG_OPCODE, EVENT, CAPACITY, TIMEOUT, CANCELLED, STOPPED, NEW_CONNECTION }
class ExchangeException(val result: ExchangeResult) : IllegalStateException(result.name)
data class LogEntry(val time: Instant, val opcode: Int?, val result: ExchangeResult)
fun interface ProtocolLog { fun record(entry: LogEntry) }

class RequestTicket internal constructor(val packet: Packet, val response: CompletableFuture<Packet>)

/** One instance per transport connection. A sequence number is used at most once per instance. */
class Exchange internal constructor(
    firstSequence: Int,
    private val log: ProtocolLog
) : AutoCloseable {
    constructor(log: ProtocolLog = ProtocolLog {}, firstSequence: Int = 0) : this(firstSequence, log)

    private class Pending(val packet: Packet, val future: CompletableFuture<Packet>) {
        var deadline: ScheduledFuture<*>? = null
    }

    private val lock = Any()
    private val pending = HashMap<Int, Pending>()
    private val events = ArrayBlockingQueue<Packet>(Limits.EVENTS)
    private val timer = ScheduledThreadPoolExecutor(1) { work -> Thread(work, "mica-protocol-deadline") }.apply {
        removeOnCancelPolicy = true
    }
    private var cursor = firstSequence.also { require(it in 0..65535) }
    private var issued = 0
    private var stopped = false

    fun begin(version: Int, command: Int, opcode: Int, body: Value, timeoutMs: Long): RequestTicket {
        require(timeoutMs > 0)
        synchronized(lock) {
            if (stopped) throw ExchangeException(ExchangeResult.STOPPED)
            if (pending.size >= Limits.PENDING) throw ExchangeException(ExchangeResult.CAPACITY)
            if (issued == 65536) throw ExchangeException(ExchangeResult.NEW_CONNECTION)
            val packet = Packet(version, command, cursor, opcode, body)
            cursor = (cursor + 1) and 65535
            issued++
            val item = Pending(packet, CompletableFuture())
            pending[packet.sequence] = item
            item.deadline = timer.schedule({
                val expired = synchronized(lock) { pending.remove(packet.sequence) }
                if (expired != null) finish(expired, ExchangeResult.TIMEOUT)
            }, timeoutMs, TimeUnit.MILLISECONDS)
            item.future.whenComplete { _, _ ->
                if (item.future.isCancelled) {
                    val removed = synchronized(lock) { pending.remove(packet.sequence) }
                    if (removed != null) {
                        item.deadline?.cancel(false)
                        record(opcode, ExchangeResult.CANCELLED)
                    }
                }
            }
            return RequestTicket(packet, item.future)
        }
    }

    /** The caller identifies reply vs event according to the selected application protocol. */
    fun reply(packet: Packet): ExchangeResult {
        val (result, item) = synchronized(lock) {
            val candidate = pending[packet.sequence]
            when {
                stopped -> ExchangeResult.STOPPED to null
                candidate == null -> ExchangeResult.LATE_OR_UNKNOWN to null
                candidate.packet.opcode != packet.opcode -> ExchangeResult.WRONG_OPCODE to null
                else -> ExchangeResult.MATCHED to pending.remove(packet.sequence)
            }
        }
        item?.deadline?.cancel(false)
        item?.future?.complete(packet)
        record(packet.opcode, result)
        return result
    }

    fun event(packet: Packet): ExchangeResult {
        val result = synchronized(lock) {
            when {
                stopped -> ExchangeResult.STOPPED
                events.offer(packet) -> ExchangeResult.EVENT
                else -> ExchangeResult.CAPACITY
            }
        }
        record(packet.opcode, result)
        return result
    }

    fun pollEvent(): Packet? = events.poll()

    override fun close() {
        val abandoned = synchronized(lock) {
            if (stopped) return
            stopped = true
            events.clear()
            pending.values.toList().also { pending.clear() }
        }
        timer.shutdownNow()
        abandoned.forEach { finish(it, ExchangeResult.STOPPED) }
        if (Thread.currentThread().name != "mica-protocol-deadline") {
            check(timer.awaitTermination(3, TimeUnit.SECONDS))
        }
    }

    private fun finish(item: Pending, result: ExchangeResult) {
        item.deadline?.cancel(false)
        item.future.completeExceptionally(ExchangeException(result))
        record(item.packet.opcode, result)
    }

    private fun record(opcode: Int, result: ExchangeResult) {
        runCatching { log.record(LogEntry(Instant.now(), opcode, result)) }
    }
}
