package mica.network

import mica.protocol.Packet
import mica.protocol.Value

internal fun checkChatSend() {
    fun obj(vararg fields: Pair<String, Value>) = Value.Object(mapOf(*fields))
    fun n(v: Long) = Value.Integer(v.toBigInteger())
    fun t(v: String) = Value.Text(v)
    val chat = (-123L).toBigInteger()
    val cid = -1000L
    val text = "Synthetic test: Привет"
    check(ChatSend.validText(text))
    check(ChatSend.validText("first\nsecond\tline"))
    for (invalid in listOf("", "  ", "\n\t", "x\r", "x\u0000", "x\u001b", "я".repeat(2049))) check(!ChatSend.validText(invalid))
    check(ChatSend.validText("я".repeat(2048)))
    check(ChatSend.requestBody(chat, text, cid) == obj(
        "chatId" to Value.Integer(chat), "notify" to Value.Bool(true),
        "message" to obj("text" to t(text), "cid" to n(cid),
            "elements" to Value.Array(emptyList()), "attaches" to Value.Array(emptyList()))))
    fun result(body: Value, cmd: Int = 1, opcode: Int = 64) =
        ChatSend.result(Packet(10, cmd, 1, opcode, body), chat, cid)
    val accepted = obj("id" to t("123"), "chatId" to Value.Integer(chat), "cid" to n(cid))
    check(result(accepted) == SendState.ACCEPTED)
    check(result(obj("message" to accepted)) == SendState.ACCEPTED)
    check(result(obj("id" to n(1))) == SendState.ACCEPTED)
    check(result(accepted, 3) == SendState.REJECTED)
    check(result(obj("error" to t("synthetic"))) == SendState.REJECTED)
    check(result(obj()) == SendState.UNCONFIRMED)
    check(result(Value.Nil) == SendState.UNCONFIRMED)
    check(result(accepted, opcode = 49) == SendState.UNCONFIRMED)
    check(result(obj("id" to n(1), "chatId" to n(99))) == SendState.UNCONFIRMED)
    check(result(obj("id" to n(1), "cid" to n(-999))) == SendState.UNCONFIRMED)
    check(result(obj("chatId" to n(99), "message" to accepted)) == SendState.UNCONFIRMED)
    check(result(obj("id" to n(0))) == SendState.UNCONFIRMED)
    println("PASS text send: payload, bounds, reply classification and correlation")
}