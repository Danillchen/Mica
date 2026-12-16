package mica.network

import mica.protocol.Value
import java.io.Console
import java.math.BigInteger
import java.util.concurrent.TimeUnit

    internal fun ChatHistory.open(network: Network, snapshot: ChatSnapshot?, console: Console, me: BigInteger?) {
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
                if (network.state == ConnectionState.OPEN) printChatList(snapshot, state)
            }
        }
        if (network.state != ConnectionState.OPEN) println("Connection closed; returning to session manager.")
    }