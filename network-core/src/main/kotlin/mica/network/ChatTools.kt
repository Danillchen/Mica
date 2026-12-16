package mica.network

import mica.protocol.Value
import java.math.BigInteger

internal data class Delivery(val notify: Boolean = true, val whenMillis: Long? = null)
internal data class MessagePin(val id: String, val text: String)
internal data class PollOption(val id: Long, val text: String, val votes: Long = 0, val mine: Boolean = false)
internal data class ChatPoll(val id: Long, val title: String, val options: List<PollOption>,
    val total: Long = 0, val settings: Int = 0) {
    fun updated(state: Value?): ChatPoll {
        val f = (state as? Value.Object)?.fields ?: return this
        val counts = (f["result"] as? Value.Array)?.values.orEmpty().take(50)
            .mapNotNull { (it as? Value.Object)?.fields }.associateBy { it["answerId"].chatNumericId() }
        return copy(total = f["total"].nonnegativeLong() ?: total, options = options.map { option ->
            val result = counts[option.id.toBigInteger()] ?: return@map option
            option.copy(votes = result["voteCount"].nonnegativeLong() ?: option.votes,
                mine = result["options"].nonnegativeLong()?.let { it and 1L != 0L } ?: option.mine)
        })
    }
}

private fun Value?.nonnegativeLong() = chatNumericId()?.takeIf { it.signum() >= 0 && it.bitLength() <= 63 }?.toLong()

internal object ChatTools {
    const val PIN = 55
    const val SEARCH = 73
    const val CONTACTS = 32
    const val POLLS = 306
    const val VOTE = 304
    const val HISTORY = 49
    private fun number(id: Long) = Value.Integer(id.toBigInteger())
    private fun Value?.fields() = (this as? Value.Object)?.fields.orEmpty()
    private fun Value?.items() = (this as? Value.Array)?.values.orEmpty()
    private fun Value?.text() = (this as? Value.Text)?.value

    fun pinRequest(chat: BigInteger, message: BigInteger?, notify: Boolean) = LocalContract.fields(
        "chatId" to Value.Integer(chat), "notifyPin" to Value.Bool(notify),
        "pinMessageId" to Value.Integer(message ?: BigInteger.ZERO)
    )

    fun pin(raw: Value?): MessagePin? {
        val f = raw.fields()
        val id = f["id"].chatNumericId()?.takeIf { it.signum() > 0 } ?: return null
        if (f["status"].text() == "REMOVED") return null
        return MessagePin(id.toString(), f["text"].text()?.take(160)?.let(ChatList::safeTitle)
            ?.takeIf { it.isNotBlank() } ?: "Закреплённое сообщение")
    }

    fun members(raw: Value?, names: Map<BigInteger, String>, me: BigInteger?): Map<String, String> =
        raw.fields().keys.asSequence().mapNotNull { it.toBigIntegerOrNull() }
            .filter { it != me && it.signum() > 0 && it.bitLength() <= 63 }.take(512)
            .associate { it.toString() to (names[it]?.let(ChatList::safeTitle) ?: "") }

    fun query(chat: BigInteger, text: String) = LocalContract.fields(
        "chatId" to Value.Integer(chat), "query" to Value.Text(text.trim().take(256)), "count" to number(30)
    )

    fun delayed(chat: BigInteger) = LocalContract.fields(
        "chatId" to Value.Integer(chat), "from" to number(1), "backward" to number(100),
        "forward" to number(0), "forwardTime" to number(0), "backwardTime" to number(0),
        "getChat" to Value.Bool(false), "getMessages" to Value.Bool(true),
        "itemType" to Value.Text("DELAYED"), "interactive" to Value.Bool(true)
    )

    fun parsePoll(raw: Value?): ChatPoll? {
        val f = raw.fields()
        val id = (f["pollId"] ?: f["id"]).nonnegativeLong()?.takeIf { it > 0 } ?: return null
        val options = f["answers"].items().take(50).mapNotNull { item ->
            val fields = item.fields()
            PollOption(fields["answerId"].nonnegativeLong() ?: return@mapNotNull null,
                fields["text"].text()?.take(256) ?: return@mapNotNull null)
        }.distinctBy { it.id }
        return ChatPoll(id, f["title"].text()?.take(512) ?: "Опрос", options,
            settings = f["settings"].nonnegativeLong()?.toInt() ?: 0).updated(f["state"])
    }

    fun pollIn(fields: Map<String, Value>): ChatPoll? = fields["attaches"].items().take(32)
        .firstOrNull { it.fields()["_type"].text() == "POLL" }?.let(::parsePoll)

    fun createPoll(question: String, options: List<String>): Value.Object {
        require(question.isNotBlank() && question.length <= 255)
        require(options.size in 2..10 && options.all { it.isNotBlank() && it.length <= 100 })
        require(options.map { it.trim().lowercase() }.distinct().size == options.size)
        // No anonymous or multi-select flags until their wire values are confirmed.
        return LocalContract.fields("_type" to Value.Text("POLL"), "title" to Value.Text(question.trim()),
            "settings" to number(0), "answers" to Value.Array(options.map {
                LocalContract.fields("text" to Value.Text(it.trim()))
            }))
    }

    fun validPoll(raw: Value.Object): Boolean = runCatching {
        val options = raw.fields["answers"].items().map { it.fields()["text"].text().orEmpty() }
        createPoll(raw.fields["title"].text().orEmpty(), options) == raw
    }.getOrDefault(false)

    fun pollRequest(chat: BigInteger, id: BigInteger, pollId: Long) = LocalContract.fields(
        "chatId" to Value.Integer(chat), "polls" to Value.Array(listOf(LocalContract.fields(
            "messageId" to Value.Integer(id), "pollId" to number(pollId))))
    )
    fun vote(chat: BigInteger, id: BigInteger, poll: ChatPoll, selected: Set<Long>): Value.Object {
        require(selected.isNotEmpty() && selected.all { target -> poll.options.any { it.id == target } })
        return LocalContract.fields("chatId" to Value.Integer(chat), "messageId" to Value.Integer(id),
            "pollId" to number(poll.id), "answersIds" to Value.Array(selected.map(::number)))
    }
}
