package mica.android

import kotlinx.coroutines.runBlocking
import mica.network.*
import mica.protocol.Packet
import mica.protocol.PacketCodec
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class MessageFeaturesTests {
    private fun n(id: Long) = Value.Integer(id.toBigInteger())
    private fun t(s: String) = Value.Text(s)
    private fun obj(vararg f: Pair<String, Value>) = Value.Object(mapOf(*f))
    private fun arr(vararg list: Value) = Value.Array(list.toList())
    private fun roundTrip(op: Int, body: Value.Object) =
        PacketCodec.decode(PacketCodec.encode(Packet(10, 0, 1, op, body)))
    private val chat = (-5).toBigInteger()

    @Test fun screenProfileSurvivesEncoding() {
        val agent = installationProfile(java.util.UUID.randomUUID(), java.util.UUID.randomUUID()).userAgent(false)
        val fields = (roundTrip(6, agent).body as Value.Object).fields
        assertEquals(t("DESKTOP"), fields["deviceType"])
        assertEquals(t("Mimp"), fields["deviceName"])
    }

    @Test fun codeRoundTripsWithEmojiTabsAndBlankLines() {
        val code = "    fun run() {\n\tprintln(42)\n\n    }\n"
        val prefix = "🧑‍💻 Пример\n"
        val text = prefix + code + "И ещё: abc"
        val marks = listOf(TextMark("MONOSPACED", prefix.length, code.length),
            TextMark("MONOSPACED", text.length - 3, 3), TextMark("STRONG", 0, prefix.length))
        val sent = ChatSend.requestBody(chat, text, -123, marks = marks)
        val message = ((roundTrip(64, sent).body as Value.Object).fields["message"] as Value.Object).fields
        val parsed = MessageFeatures.parse(message)
        assertEquals(marks, parsed.marks)
        assertEquals(listOf(code, "abc"), codeFragments(text, parsed.marks))
        assertEquals(t(text), message["text"])
        assertEquals(text, styledMessage(text, marks).text)
        assertEquals(message["elements"], ChatMessageActions.editBody(chat, 1.toBigInteger(), text, marks).fields["elements"])
    }

    @Test fun invalidRangesCannotSplitEmojiOverflowOrHideBadLink() {
        val text = "😀abc"
        val invalid = listOf(TextMark("STRONG", 0, 1), TextMark("STRONG", 1, 2),
            TextMark("STRONG", 2, Int.MAX_VALUE), TextMark("LINK", 2, 3, "file:///tmp"),
            TextMark("LINK", 2, 3, "https://user@host.com"), TextMark("BLAH", 0, 2))
        for (mark in invalid) assertFalse(MessageFeatures.valid(text, mark))
        assertTrue(MessageFeatures.valid(text, TextMark("STRONG", 0, 2)))
        assertTrue(MessageFeatures.parse(mapOf("text" to t(text), "elements" to arr(
            obj("type" to t("STRONG"), "from" to n(-1), "length" to n(1))))).marks.isEmpty())
    }

    @Test fun selectionToggleAndEditsKeepOuterStyles() {
        val old = listOf(TextMark("STRONG", 0, 6))
        assertEquals(listOf(TextMark("STRONG", 0, 2), TextMark("STRONG", 4, 2)),
            toggleMark(old, TextMark("STRONG", 2, 2)))
        assertEquals(listOf(TextMark("STRONG", 0, 7)), adjustMarks("abcdef", "abXcdef", old))
        assertEquals(listOf(TextMark("STRONG", 2, 6)), adjustMarks("abcdef", "😀abcdef", old))
        assertTrue(adjustMarks("abcdef", "", old).isEmpty())
    }

    @Test fun linksDoNotActivateInsideCode() {
        val text = "https://max.ru https://example.org."
        val link = autoLinks(text, listOf(TextMark("MONOSPACED", 0, 14))).single()
        assertEquals("https://example.org", link.url)
        assertEquals(listOf(link), MessageFeatures.parse(mapOf("text" to t(text),
            "elements" to MessageFeatures.elements(text, listOf(link)))).marks)
    }

    @Test fun reactionReplacementRemovalAndEventRouting() {
        val summary = ReactionSummary(mapOf("🔥" to 2, "👍" to 1), "👍")
        val next = summary.withMine("🔥")
        assertEquals(mapOf("🔥" to 3), next.counts)
        assertEquals(next, next.withMine("🔥"))
        assertEquals(mapOf("🔥" to 2), next.withMine(null).counts)
        val info = obj("counters" to arr(obj("reaction" to t("🔥"), "count" to n(3)),
            obj("reaction" to t("bad\n"), "count" to n(4))), "yourReaction" to t("🔥"))
        val packet = roundTrip(155, obj("chatId" to n(-5), "messageId" to n(42), "reactionInfo" to info))
        assertEquals(ReactionEvent("-5", "42", next, true), MessageFeatures.event(packet))
        assertNull(MessageFeatures.event(packet.copy(command = 1)))
        assertNull(MessageFeatures.event(packet.copy(opcode = 128)))
        val add = MessageFeatures.reactionBody(chat, 42.toBigInteger(), "🔥")
        assertEquals(obj("reactionType" to t("EMOJI"), "id" to t("🔥")), add.fields["reaction"])
        assertFalse("reaction" in MessageFeatures.reactionBody(chat, 42.toBigInteger(), null).fields)
    }

    @Test fun stickerHistoryAndRemoval() {
        val sticker = MessageFeatures.stickerBody(44)
        val message = obj("id" to n(1), "attaches" to arr(sticker))
        val row = ChatHistory.parse(obj("messages" to arr(message)), chat).messages.single()
        assertEquals(44L, row.extras.sticker?.id)
        val sent = ChatSend.requestBody(chat, "", -2, listOf(sticker))
        assertEquals(arr(sticker), (sent.fields["message"] as Value.Object).fields["attaches"])
        assertTrue(runCatching { ChatSend.requestBody(chat, "text", -1, listOf(sticker)) }.isFailure)
        assertTrue(runCatching { MessageFeatures.stickerBody(-1) }.isFailure)
        val original = ConversationMessage("1", null, null, null, false, false, true, extras = row.extras)
        assertEquals(MessageExtras(), ConversationMerge.reconcile(original, ConversationEvents.removed("1")).extras)
    }

    @Test fun stickerCatalogOrdersByRequestedIdsAndIgnoresUnrequestedAssets() = runBlocking {
        val catalog = MessageCatalog { opcode, payload ->
            assertEquals(28, opcode)
            assertEquals(t("STICKER"), payload.fields["type"])
            obj("stickers" to arr(obj("id" to n(4)), obj("id" to n(1)), obj("id" to n(8))))
        }
        assertEquals(listOf(1L, 4L), catalog.stickers(listOf(1, 4)).map { it.id })
        assertTrue(runCatching { MessageFeatures.assets(true, List(101) { 1 }) }.isFailure)
    }
}
