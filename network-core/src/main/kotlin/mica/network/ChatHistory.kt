package mica.network

import mica.protocol.Value
import java.io.Console
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

internal enum class HistoryState { MISSING, INVALID, PRESENT }
internal data class HistoryMessage(
    val id: BigInteger,
    val sender: BigInteger?,
    val time: Long?,
    val text: String?,
    val removed: Boolean,
    val hasAttachments: Boolean
)
internal data class HistorySnapshot(val state: HistoryState, val messages: List<HistoryMessage>, val skipped: Int = 0)

internal object ChatHistory {
    private const val OPCODE = 49
    private const val COUNT = 20
    private val dateFormat = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault())
    private fun Value?.fields() = (this as? Value.Object)?.fields.orEmpty()
    private fun Value?.integer() = (this as? Value.Integer)?.value
    private fun Value?.text() = (this as? Value.Text)?.value
    private fun number(n: Long) = Value.Integer(n.toBigInteger())

    fun ownId(body: Value.Object): BigInteger? = body.fields["profile"].fields()["contact"].fields()["id"].integer()

    internal fun requestBody(chat: ChatSummary, now: Long): Value.Object = Value.Object(mapOf(
        "chatId" to Value.Integer(chat.id), "from" to number(now),
        "backward" to number(COUNT.toLong()), "forward" to number(0),
        "backwardTime" to number(0), "forwardTime" to number(0),
        "getChat" to Value.Bool(false), "getMessages" to Value.Bool(true),
        "itemType" to Value.Text("REGULAR"), "interactive" to Value.Bool(false)
    ))

    internal fun selection(input: String?, count: Int): Int? = input?.trim()?.toIntOrNull()
        ?.takeIf { it in 1..count }?.minus(1)

    internal fun parse(body: Value.Object, chatId: BigInteger): HistorySnapshot {
        val raw = body.fields["messages"] ?: return HistorySnapshot(HistoryState.MISSING, emptyList())
        val items = (raw as? Value.Array)?.values ?: return HistorySnapshot(HistoryState.INVALID, emptyList())
        val messages = linkedMapOf<BigInteger, HistoryMessage>()
        var skipped = 0
        for (item in items) {
            val f = item.fields()
            val id = f["id"].chatNumericId()
            if (id == null || id in messages || (f["chatId"] != null && f["chatId"] != Value.Nil && f["chatId"].chatNumericId() != chatId)) {
                skipped++
                continue
            }
            val time = f["time"].integer()?.takeIf { it.signum() >= 0 && it.bitLength() <= 63 }?.toLong()
            val removed = f["status"].text() == "REMOVED"
            messages[id] = HistoryMessage(id, f["sender"].chatNumericId(), time,
                if (removed) null else f["text"].text(), removed,
                (f["attaches"] as? Value.Array)?.values?.isNotEmpty() == true)
        }
        val ordered = messages.values.sortedWith(compareBy<HistoryMessage> { it.time ?: Long.MIN_VALUE }.thenBy { it.id })
        return HistorySnapshot(HistoryState.PRESENT, ordered.takeLast(COUNT), skipped)
    }

    internal fun safeText(text: String): String = text.take(4096).map {
        if (Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt() ||
            it == '\u2028' || it == '\u2029') ' ' else it
    }.joinToString("").trim() + if (text.length > 4096) "..." else ""

    private fun timeLabel(time: Long?): String = if (time == null) "?" else
        runCatching { dateFormat.format(Instant.ofEpochMilli(time)) }.getOrDefault("?")

    internal fun lines(snapshot: HistorySnapshot, chat: ChatSummary, me: BigInteger?, names: Map<BigInteger, String> = emptyMap()): List<String> {
        if (snapshot.state != HistoryState.PRESENT) return listOf("HISTORY.${snapshot.state}")
        val header = "Messages received: ${snapshot.messages.size}; skipped: ${snapshot.skipped}"
        return listOf(header) + snapshot.messages.map { message ->
            val sender = when {
                me != null && message.sender == me -> "You"
                chat.peerId != null && message.sender == chat.peerId -> chat.title?.let(ChatList::safeTitle)?.takeIf { it.isNotBlank() } ?: "Peer"
                else -> names[message.sender]?.let(ChatList::safeTitle)?.takeIf { it.isNotBlank() } ?: "Sender"
            }
            val content = when {
                message.removed -> "[Removed message]"
                else -> message.text?.let(::safeText)?.takeIf { it.isNotBlank() }
                    ?: if (message.hasAttachments) "[Attachment]" else "[No text]"
            }
            "[${timeLabel(message.time)}] $sender: $content"
        }
    }

    fun open(network: Network, snapshot: ChatSnapshot?, console: Console, me: BigInteger?) {
        if (snapshot == null || snapshot.state != ChatFieldState.PRESENT || snapshot.chats.isEmpty()) return
        val state = ChatRead.State(snapshot.chats)
        val router = ChatLive.Router(me, state)
        ChatLive.listen(network, router).use {
            while (network.state == ConnectionState.OPEN) {
                val input = console.readLine("Select chat (1-%d, Enter to exit): ", snapshot.chats.size)
                if (network.state != ConnectionState.OPEN) return
                if (input.isNullOrBlank()) return
                val index = selection(input, snapshot.chats.size)
                if (index == null) { println("HISTORY.INVALID_SELECTION"); continue }
                val chat = snapshot.chats[index]
                val title = chat.title?.let(ChatList::safeTitle)?.takeIf { it.isNotBlank() } ?: "Unnamed chat"
                println("Opening chat: $title")
                router.begin(chat)
                val reply = try {
                    network.request(OPCODE, requestBody(chat, System.currentTimeMillis()), 10000).get(11, TimeUnit.SECONDS)
                } catch (_: Exception) { router.leave(); println("HISTORY.REQUEST_FAILED"); return }
                val body = reply.body as? Value.Object
                if (reply.command != 1 || reply.opcode != OPCODE || body == null || body.fields.containsKey("error")) {
                    router.leave()
                    println("HISTORY.REJECTED")
                    continue
                }
                val history = parse(body, chat.id)
                val names = ChatSenderNames.load(network, history, chat, me)
                lines(history, chat, me, names).forEach { println(it) }
                if (history.state == HistoryState.PRESENT) {
                    println("LIVE: Listening for messages in this chat.")
                    router.enter(chat, history, names).forEach(::println)
                    try {
                        while (network.state == ConnectionState.OPEN && ChatSend.prompt(network, chat, console) {
                            ChatRead.mark(network, chat, router.latest(), state)
                        }) { }
                    } finally { router.leave() }
                } else router.leave()
                if (network.state == ConnectionState.OPEN) ChatList.print(snapshot, state)
            }
        }
        if (network.state != ConnectionState.OPEN) println("Connection closed; returning to session manager.")
    }
}
