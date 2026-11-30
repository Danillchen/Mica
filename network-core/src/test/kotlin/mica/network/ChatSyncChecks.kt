package mica.network
import mica.protocol.Value

internal fun checkChatSync() {
    fun obj(vararg v: Pair<String, Value>) = Value.Object(mapOf(*v))
    fun n(v: Long) = Value.Integer(v.toBigInteger())
    fun t(v: String) = Value.Text(v)
    fun arr(vararg v: Value) = Value.Array(v.toList())
    val initial = obj("profile" to obj("contact" to obj("id" to n(1))), "chats" to arr(
        obj("id" to n(10), "type" to t("DIALOG"), "participants" to obj("1" to n(0), "2" to n(0)), "lastEventTime" to n(100)),
        obj("id" to n(11), "type" to t("CHAT"), "lastEventTime" to n(50), "title" to t("Group"))))
    val first = ChatList.parse(initial)
    check(ChatSync.nextMarker(first) == 50.toBigInteger())
    check(ChatSync.missingPeers(first) == listOf(2.toBigInteger()))
    val page = ChatList.parse(obj("chats" to arr(obj("id" to n(11), "type" to t("CHAT")), obj("id" to n(12), "type" to t("CHANNEL")))))
    val merged = ChatSync.merge(first, page)
    check(merged.chats.map { it.id } == listOf(10, 11, 12).map { it.toBigInteger() })
    check(merged.chats[1].title == "Group" && ChatSync.nextMarker(merged) == null)
    val contacts = obj("contacts" to arr(obj("id" to n(2), "names" to arr(obj("name" to t("Synthetic name")))),
        obj("id" to n(99), "names" to arr(obj("name" to t("Unrequested"))))))
    check(ChatSync.enrich(merged, contacts, emptyList()).chats.first().title == null)
    check(ChatSync.enrich(merged, contacts, listOf(2.toBigInteger())).chats.first().title == "Synthetic name")
    val schema = ChatSync.schema(obj("token" to t("SECRET_VALUE"), "chats" to arr(obj("unreadCount" to n(3), "participants" to obj("123456789" to n(0)), "title" to t("PRIVATE_NAME"))))).joinToString()
    check("unreadCount:integer" in schema && "participants:map" in schema)
    check(listOf("SECRET_VALUE", "PRIVATE_NAME", "123456789", "token").none { it in schema })
    println("PASS bounded chat sync: marker, deduplication, known peer lookup, schema privacy")
}