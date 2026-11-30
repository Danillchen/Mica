package mica.network

import mica.protocol.Packet
import mica.protocol.Value
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicBoolean

internal data class LiveMessage(val chatId: BigInteger, val message: HistoryMessage)

internal object ChatLive {

    // PyMax uses a root message, while some protocol variants use a nested message.
    internal fun parse(packet: Packet): LiveMessage? {
        if (packet.command != 0 || packet.opcode != 128) return null
        val root = packet.body as? Value.Object ?: return null
        if (root.fields.containsKey("error")) return null
        val nested = root.fields["message"]
        val message = if (nested == null) root else nested as? Value.Object ?: return null
        val outer = root.fields["chatId"]
        val inner = message.fields["chatId"]
        val chatId = (outer ?: inner).chatNumericId() ?: return null
        if (inner != null && inner.chatNumericId() != chatId) return null
        val status = (message.fields["status"] as? Value.Text)?.value
        if (status == "REMOVED" || status == "EDITED") return null
        val parsed = ChatHistory.parse(Value.Object(mapOf("messages" to Value.Array(listOf(message)))), chatId)
        val item = parsed.messages.singleOrNull() ?: return null
        if (item.id.signum() <= 0) return null
        return LiveMessage(chatId, item)
    }

    // Only bounded IDs in memory; no content persistence.
    internal class Seen {
        private val ids = LinkedHashSet<Pair<BigInteger, BigInteger>>()
        @Synchronized fun add(chat: BigInteger, id: BigInteger): Boolean {
            if (!ids.add(chat to id)) return false
            if (ids.size > 2048) ids.remove(ids.first())
            return true
        }
    }

    internal class Router(private val me: BigInteger?, private val state: ChatRead.State = ChatRead.State()) {
        private val seen = Seen()
        private var active: ChatSummary? = null
        private var names = emptyMap<BigInteger, String>()
        private var last: HistoryMessage? = null
        private var loading: BigInteger? = null
        private val pending = ArrayDeque<HistoryMessage>()
        private var dropped = false

        @Synchronized fun begin(chat: ChatSummary) {
            leave()
            loading = chat.id
        }
        private fun newer(item: HistoryMessage) {
            if (item.time == null || item.removed || item.id.signum() <= 0) return
            val current = last
            if (current == null || item.time > (current.time ?: Long.MIN_VALUE) ||
                (item.time == current.time && item.id > current.id)) last = item
        }
        @Synchronized fun latest(): HistoryMessage? = last
        @Synchronized fun enter(
            chat: ChatSummary, initial: HistorySnapshot, senderNames: Map<BigInteger, String> = emptyMap()
        ): List<String> {
            last = null
            names = senderNames.toMap()
            initial.messages.forEach { seen.add(chat.id, it.id); newer(it) }
            active = chat
            val initialIds = initial.messages.mapTo(hashSetOf()) { it.id }
            val lines = buildList {
                if (loading == chat.id) {
                    if (dropped) add("LIVE: Some events were omitted while loading history.")
                    pending.filterNot { it.id in initialIds }.forEach { addAll(render(chat, it)) }
                }
            }
            loading = null
            pending.clear()
            dropped = false
            return lines
        }

        @Synchronized fun leave() {
            active = null
            last = null
            names = emptyMap()
            loading = null
            pending.clear()
            dropped = false
        }

        private fun render(chat: ChatSummary, item: HistoryMessage): List<String> {
            newer(item)
            val message = HistorySnapshot(HistoryState.PRESENT, listOf(item))
            return ChatHistory.lines(message, chat, me, names).drop(1).map { "LIVE $it" }
        }

        @Synchronized fun route(packet: Packet): List<String> {
            state.observe(packet, me)
            val event = parse(packet) ?: return emptyList()
            if (!seen.add(event.chatId, event.message.id)) return emptyList()
            if (me == null || event.message.sender != me) state.invalidate(event.chatId)
            if (loading == event.chatId) {
                if (pending.size == 64) { pending.removeFirst(); dropped = true }
                pending.addLast(event.message)
                return emptyList()
            }
            val chat = active
            if (chat == null) return listOf("LIVE: New message in chat list.")
            if (event.chatId != chat.id) return listOf("LIVE: New message in another chat.")
            return render(chat, event.message)
        }
    }

    fun listen(network: Network, router: Router): AutoCloseable {
        val stop = AtomicBoolean(false)
        val reader = Thread({
            try {
                while (!stop.get() && network.state == ConnectionState.OPEN) {
                    val packet = network.pollEvent()
                    if (packet == null) { Thread.sleep(100); continue }
                    router.route(packet).forEach { println("\n$it") }
                }
                if (!stop.get()) println("\nLIVE: Connection closed. Press Enter to return.")
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }, "mica-console-events").apply { isDaemon = true; start() }
        return AutoCloseable { stop.set(true); reader.interrupt(); reader.join(1000) }
    }
}
