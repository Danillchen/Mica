package mica.network

import mica.protocol.Value

internal fun checkChatHistory() {
    fun obj(vararg v: Pair<String, Value>) = Value.Object(mapOf(*v))
    fun n(v: Long) = Value.Integer(v.toBigInteger())
    fun t(v: String) = Value.Text(v)
    fun arr(vararg v: Value) = Value.Array(v.toList())
    val chat = ChatSummary(10.toBigInteger(), "Synthetic peer", ChatKind.DIALOG, null, null, 2.toBigInteger())
    check(ChatHistory.ownId(obj("profile" to obj("contact" to obj("id" to n(1))))) == 1.toBigInteger())
    check(ChatHistory.selection(" 2 ", 2) == 1)
    for (input in listOf(null, "", "0", "3", "x", "-1")) check(ChatHistory.selection(input, 2) == null)
    val req = ChatHistory.requestBody(chat, 123).fields
    check(req == mapOf("chatId" to n(10), "from" to n(123), "backward" to n(20), "forward" to n(0),
        "backwardTime" to n(0), "forwardTime" to n(0), "getChat" to Value.Bool(false),
        "getMessages" to Value.Bool(true), "itemType" to t("REGULAR"), "interactive" to Value.Bool(false)))
    check(ChatHistory.parse(obj(), chat.id).state == HistoryState.MISSING)
    check(ChatHistory.parse(obj("messages" to n(1)), chat.id).state == HistoryState.INVALID)
    check(ChatHistory.parse(obj("messages" to arr()), chat.id).messages.isEmpty())
    val snapshot = ChatHistory.parse(obj("messages" to arr(
        obj("id" to n(2), "sender" to n(1), "time" to n(200), "text" to t("Hello")),
        obj("id" to t("1"), "sender" to n(2), "time" to n(100), "text" to t("Synthetic\u001b\ntext")),
        obj("id" to n(3), "status" to t("REMOVED"), "text" to t("SECRET_REMOVED")),
        obj("id" to n(4), "attaches" to arr(obj("url" to t("SECRET_URL")))),
        obj("id" to n(5), "chatId" to n(99), "text" to t("WRONG_CHAT")),
        obj("id" to n(2)), obj("text" to t("NO_ID"))
    )), chat.id)
    check(snapshot.messages.size == 4 && snapshot.skipped == 3)
    check(snapshot.messages.filter { it.time != null }.map { it.id } == listOf(1,2).map { it.toBigInteger() })
    val output = ChatHistory.lines(snapshot, chat, 1.toBigInteger()).joinToString("\n")
    check("You: Hello" in output && "Synthetic peer: Synthetic  text" in output)
    check("[Removed message]" in output && "[Attachment]" in output)
    check(listOf("SECRET_REMOVED", "SECRET_URL", "WRONG_CHAT", "NO_ID", "\u001b").none { it in output })
    val large = ChatHistory.parse(obj("messages" to Value.Array((1..25).map { obj("id" to n(it.toLong()), "time" to n(it.toLong())) })), chat.id)
    check(large.messages.size == 20 && large.messages.first().id == 6.toBigInteger())
    println("PASS chat history: request, selection, parsing, ordering, privacy and bounds")
}
