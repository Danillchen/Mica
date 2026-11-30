package mica.network

internal fun printChatList(snapshot: ChatSnapshot?, state: ChatRead.State? = null) {
        if (snapshot == null) { println("CHATS.NOT_AVAILABLE"); return }
        when (snapshot.state) {
            ChatFieldState.MISSING -> { println("CHATS.FIELD_MISSING"); return }
            ChatFieldState.INVALID -> { println("CHATS.FIELD_UNEXPECTED_TYPE"); return }
            ChatFieldState.PRESENT -> Unit
        }
        println("Chats received (current selection): ${snapshot.chats.size}; skipped: ${snapshot.skipped}")
        snapshot.chats.forEachIndexed { index, chat ->
            val title = chat.title?.let(ChatList::safeTitle)?.takeIf { it.isNotBlank() }
                ?: when (chat.kind) {
                    ChatKind.DIALOG -> "Unnamed dialog"
                    ChatKind.GROUP -> "Unnamed group"
                    ChatKind.CHANNEL -> "Unnamed channel"
                    ChatKind.UNKNOWN -> "Unnamed chat"
                }
            val unread = (if (state == null) chat.unread else state.unread(chat.id))?.toString() ?: "?"
            println("${index + 1}. [${chat.kind}] $title | unread: $unread")
        }
    }
