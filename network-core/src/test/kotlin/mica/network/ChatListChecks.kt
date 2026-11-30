package mica.network

import mica.protocol.Value

internal fun checkChatList() {
    fun obj(vararg p: Pair<String, Value>) = Value.Object(mapOf(*p))
    fun n(v: Long) = Value.Integer(v.toBigInteger())
    fun t(v: String) = Value.Text(v)
    fun arr(vararg v: Value) = Value.Array(v.toList())
    check(ChatList.parse(obj()).state == ChatFieldState.MISSING)
    check(ChatList.parse(obj("chats" to Value.Nil)).state == ChatFieldState.INVALID)
    val empty = ChatList.parse(obj("chats" to arr()))
    check(empty.state == ChatFieldState.PRESENT && empty.chats.isEmpty())
    val payload = obj(
        "profile" to obj("contact" to obj("id" to n(1))),
        "contacts" to arr(obj("id" to n(2), "names" to arr(obj("firstName" to t("Test"), "lastName" to t("User"))))),
        "chats" to arr(
            obj("id" to n(7), "type" to t("DIALOG"), "participants" to obj("1" to n(0), "2" to n(0)),
                "newMessages" to n(3), "lastEventTime" to n(123)),
            obj("id" to n(-9), "type" to t("CHAT"), "title" to t("Group")),
            obj("id" to n(0), "type" to t("CHANNEL"), "newMessages" to n(-1)),
            obj("id" to n(11), "type" to t("OTHER")),
            Value.Nil, obj("id" to n(7)), obj("id" to t("invalid"))
        )
    )
    val result = ChatList.parse(payload)
    check(result.state == ChatFieldState.PRESENT && result.chats.size == 4 && result.skipped == 3)
    check(result.chats[0].title == "Test User" && result.chats[0].kind == ChatKind.DIALOG)
    check(result.chats[0].unread == 3.toBigInteger() && result.chats[0].lastEventTime == 123.toBigInteger())
    check(result.chats[1].id == (-9).toBigInteger() && result.chats[1].kind == ChatKind.GROUP)
    check(result.chats[2].unread == null && result.chats[2].kind == ChatKind.CHANNEL)
    check(result.chats[3].kind == ChatKind.UNKNOWN && result.chats[3].title == null)
    check(ChatList.safeTitle("A\u001b\nB\u202eC") == "A  B C")
    check(ChatList.safeTitle("x".repeat(200)).length == 200)
    println("PASS initial chat list: schema, names, kinds, missing fields, malformed rows, terminal safety")
}
