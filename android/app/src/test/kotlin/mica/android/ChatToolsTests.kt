package mica.android

import kotlinx.coroutines.runBlocking
import mica.network.*
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class ChatToolsTests {
    private fun n(value: Long) = Value.Integer(value.toBigInteger())
    private fun t(text: String) = Value.Text(text)
    private fun obj(vararg entries: Pair<String, Value>) = Value.Object(mapOf(*entries))
    private fun arr(vararg list: Value) = Value.Array(list.toList())
    private val group = Chat("-11", "Тест", "", kind = ChatKind.GROUP)
    private val chat = group.id.toBigInteger()

    @Test fun scheduledAndSilentPreserveReplyAndFormatting() {
        val text = "Пример"
        val marks = listOf(TextMark("STRONG", 0, text.length))
        val body = ChatSend.requestBody(chat, text, -11, replyId = 9.toBigInteger(),
            marks = marks, delivery = Delivery(false, 2010000000000))
        val message = (body.fields["message"] as Value.Object).fields
        assertEquals(Value.Bool(false), body.fields["notify"])
        assertEquals(obj("notifySender" to Value.Bool(true), "timeToFire" to n(2010000000000)), message["delayedAttributes"])
        assertEquals(marks, MessageFeatures.parse(message).marks)
        assertEquals(n(9), (message["link"] as Value.Object).fields["messageId"])
        val normal = ChatSend.requestBody(chat, text, -12)
        assertEquals(Value.Bool(true), normal.fields["notify"])
        assertFalse((normal.fields["message"] as Value.Object).fields.containsKey("delayedAttributes"))
    }

    @Test fun mentionUsesEntityIdAndEditingNameRemovesAssociation() {
        val mark = TextMark("USER_MENTION", 0, 4, entityId = 123L)
        val text = "@Яна привет"
        val elements = MessageFeatures.elements(text, listOf(mark))
        assertEquals(n(123), (elements.values.single() as Value.Object).fields["entityId"])
        assertEquals(listOf(mark), MessageFeatures.parse(mapOf("text" to t(text), "elements" to elements)).marks)
        assertTrue(adjustMarks(text, "@Ира привет", listOf(mark)).isEmpty())
        assertEquals(2, adjustMarks(text, "😀$text", listOf(mark)).single().from)
        assertFalse(MessageFeatures.valid(text, mark.copy(entityId = null)))
    }

    @Test fun pinAndUnpinUseChatAndServerMessageIds() {
        val pin = ChatTools.pin(obj("id" to t("123"), "text" to t("Встреча")))
        assertEquals(MessagePin("123", "Встреча"), pin)
        assertEquals(n(123), ChatTools.pinRequest(chat, 123.toBigInteger(), false).fields["pinMessageId"])
        assertEquals(obj("chatId" to n(-11), "pinMessageId" to n(0), "notifyPin" to Value.Bool(false)),
            ChatTools.pinRequest(chat, null, false))
        assertNull(ChatTools.pin(obj("id" to n(1), "status" to t("REMOVED"))))
    }

    @Test fun pollChecksOptionsAndCorrelatesAnswerState() {
        val options = listOf("Пн", "Вт")
        val poll = ChatTools.createPoll("Когда?", options)
        assertEquals(n(0), poll.fields["settings"])
        assertTrue(ChatTools.validPoll(poll))
        assertTrue(runCatching { ChatTools.createPoll("Когда?", listOf(" А", "а")) }.isFailure)
        assertTrue(runCatching { ChatTools.createPoll("Когда?", listOf("А")) }.isFailure)
        assertNotNull(ChatSend.requestBody(chat, "", -5, listOf(poll)))
        val raw = obj("pollId" to n(1), "title" to t("Когда?"), "answers" to arr(
            obj("answerId" to n(7), "text" to t("Пн")), obj("answerId" to n(8), "text" to t("Вт"))))
        val parsed = requireNotNull(ChatTools.parsePoll(raw))
        val state = obj("total" to n(2), "result" to arr(obj("answerId" to n(8), "voteCount" to n(2), "options" to n(1))))
        val updated = parsed.updated(state)
        assertTrue(updated.options.last().mine)
        assertEquals(2L, updated.options.last().votes)
        assertFalse(updated.options.first().mine)
        assertEquals(arr(n(8)), ChatTools.vote(chat, 9.toBigInteger(), parsed, setOf(8L)).fields["answersIds"])
        assertTrue(runCatching { ChatTools.vote(chat, 9.toBigInteger(), parsed, setOf(100L)) }.isFailure)
    }

    @Test fun searchDoesNotMixChatsOrReturnDeletedMessages() = runBlocking {
        val catalog = MessageCatalog { opcode, body ->
            assertEquals(73, opcode)
            assertEquals(n(-11), body.fields["chatId"])
            assertEquals(t("hello"), body.fields["query"])
            obj("result" to arr(
                obj("message" to obj("id" to n(1), "chatId" to n(-11), "text" to t("hello"))),
                obj("id" to n(2), "chatId" to n(-22), "text" to t("hello")),
                obj("id" to n(1), "text" to t("duplicate")),
                obj("id" to n(3), "status" to t("REMOVED"), "text" to t("hello"))
            ))
        }
        assertEquals(listOf("hello"), catalog.search(group, " hello ").map(MessageHit::text))
    }

    @Test fun delayedHistoryOmitsRegularMessages() = runBlocking {
        val catalog = MessageCatalog { opcode, body ->
            assertEquals(49, opcode)
            assertEquals(t("DELAYED"), body.fields["itemType"])
            obj("messages" to arr(obj("id" to n(2), "text" to t("normal")),
                obj("id" to n(3), "text" to t("scheduled"), "delayedAttributes" to obj("timeToFire" to n(555)))))
        }
        assertEquals(555L, catalog.search(group, null).single().time)
    }

    @Test fun reconnectRefreshesReactionsWithoutResurrectingDeletedContent() {
        val before = ConversationMessage("4", "8", 9L, "abc", false, false, false,
            extras = MessageExtras(reactions = ReactionSummary(mapOf("👍" to 1), "👍"),
                marks = listOf(TextMark("STRONG", 0, 3))))
        val fresh = before.copy(extras = MessageExtras(reactions = ReactionSummary(mapOf("🔥" to 4))))
        val result = refreshExtras(listOf(before), listOf(fresh)).single()
        assertEquals(fresh.extras.reactions, result.extras.reactions)
        assertEquals(before.extras.marks, result.extras.marks)
        val tombstone = ConversationEvents.removed("4")
        assertEquals(tombstone, refreshExtras(listOf(tombstone), listOf(fresh)).single())
    }

    @Test fun livePinOnlyUpdatesMatchingChat() {
        val other = group.copy(id = "-12")
        fun event(id: Long, name: String) = mica.protocol.Packet(10, 0, 1, 128,
            obj("chatId" to n(-11), "message" to obj("id" to n(id), "time" to n(100 + id), "sender" to n(7),
                "attaches" to arr(obj("_type" to t("CONTROL"), "event" to t(name),
                    "pinnedMessage" to obj("id" to n(42), "text" to t("Встреча")))))))
        val updater = ChatListEvents(7.toBigInteger())
        val pinned = updater.apply(listOf(group, other), event(5, "pin")) { "" }
        assertEquals(MessagePin("42", "Встреча"), pinned.first().pinnedMessage)
        assertNull(pinned.last().pinnedMessage)
        assertNull(updater.apply(pinned, event(6, "unpin")) { "" }.first().pinnedMessage)
    }
}
