package mica.network

import mica.protocol.Problem
import java.util.concurrent.CompletableFuture

enum class NetworkProblem { DNS, TCP, TRANSPORT, TLS, WEBSOCKET, APPLICATION_REJECTED, TIMEOUT, SIZE, FORMAT, COMPRESSION, CAPACITY, CLOSED }
enum class SessionReplyKind { NOT_FOUND, SERVER_ERROR, ERROR_IN_SUCCESS, AMBIGUOUS_ERROR_FIELD }
enum class SessionErrorCode { FAIL_LOGIN_TOKEN, APP_ID_REQUIRED }
data class SessionReplyDetail(
    val kind: SessionReplyKind,
    val code: SessionErrorCode?,
    val shape: String,
    internal val terminalCode: String?,
    internal val command: Int,
    internal val opcode: Int,
    internal val messageDescription: String,
    internal val additionalFields: List<String>
) {
    internal fun terminalSummary(): String {
        val description = when (kind) {
            SessionReplyKind.NOT_FOUND -> "Server returned not found for sessionInit."
            SessionReplyKind.SERVER_ERROR -> "Server returned an error for sessionInit."
            SessionReplyKind.ERROR_IN_SUCCESS -> "Success response carried an error field."
            SessionReplyKind.AMBIGUOUS_ERROR_FIELD -> "Success response carried an empty or ambiguous error field."
        }
        return "cmd=$command opcode=$opcode code=${terminalCode ?: code?.name ?: "unavailable"} " +
            "message=$messageDescription additionalFields=${additionalFields.size} result=${kind.name}. $description"
    }

    fun summary(): String = listOfNotNull(kind.name, code?.name, shape).joinToString(" ")
    override fun toString(): String = summary()
}
class NetworkFailure(val problem: NetworkProblem, val httpStatus: Int? = null, val sessionReply: SessionReplyDetail? = null) : IllegalStateException(problem.name)

interface TransportListener {
    fun binary(bytes: ByteArray)
    fun text(value: String)
    fun failed(problem: NetworkProblem)
}

interface WireTransport : AutoCloseable {
    fun connect(listener: TransportListener)
    fun send(bytes: ByteArray): CompletableFuture<Unit>
    fun ping(): CompletableFuture<Unit>
    fun abort(problem: NetworkProblem)
}

internal fun category(problem: Problem) = when (problem) {
    Problem.SIZE, Problem.DEPTH -> NetworkProblem.SIZE
    Problem.COMPRESSION -> NetworkProblem.COMPRESSION
    else -> NetworkProblem.FORMAT
}

internal fun <T> failedRequest(error: Throwable): CompletableFuture<T> =
    CompletableFuture<T>().apply { completeExceptionally(error) }
