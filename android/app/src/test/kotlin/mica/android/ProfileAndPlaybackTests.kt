package mica.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import mica.network.*
import mica.protocol.Value
import org.junit.Assert.*
import org.junit.Test

class ProfileAndPlaybackTests {
    private fun num(n: Long) = Value.Integer(n.toBigInteger())

    @Test fun lookupAcceptsOnlyRequestedUsersAndCachesMissingAvatar() = runBlocking {
        var calls = 0
        val directory = ParticipantDirectory({ op, body ->
            calls++
            assertEquals(32, op)
            assertEquals(1, (body.fields["contactIds"] as Value.Array).values.size)
            LocalContract.fields("contacts" to Value.Array(listOf(
                LocalContract.fields("id" to num(1), "firstName" to Value.Text("Вася"),
                    "lastName" to Value.Text("Орлов")),
                LocalContract.fields("id" to num(2), "name" to Value.Text("Другой"))
            )))
        })
        assertEquals("Вася Орлов", directory.resolve(listOf("1", "1", "0", "abc", "-3"))["1"]?.name)
        assertFalse("2" in directory.entries.value)
        directory.resolve(listOf("1"))
        assertEquals(1, calls)
        directory.clear()
        assertTrue(directory.entries.value.isEmpty())
        directory.resolve(listOf("1"))
        assertEquals(2, calls)
    }

    @Test fun clearedDirectoryRejectsRepliesFromOldSessions() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val old = CompletableDeferred<Value.Object>()
        var calls = 0
        val directory = ParticipantDirectory({ _, _ ->
            calls++
            waiting.complete(Unit)
            old.await()
        })
        val lookup = async { directory.resolve(listOf("15")) }
        waiting.await()
        assertTrue(directory.resolve(listOf("15")).isEmpty())
        assertEquals(1, calls)
        directory.clear()
        old.complete(LocalContract.fields("contacts" to Value.Array(listOf(
            LocalContract.fields("id" to num(15), "firstName" to Value.Text("Test"))))))
        assertTrue(lookup.await().isEmpty())
        assertTrue(directory.entries.value.isEmpty())
    }

    @Test fun dialogAndGroupUseStringIdsAndNonContactDisplayNames() {
        val profile = LocalContract.fields("id" to Value.Text("86"), "displayName" to Value.Text("Иван"))
        val body = LocalContract.fields("contacts" to Value.Array(listOf(profile)))
        val chat = ChatSummary(55.toBigInteger(), null, ChatKind.DIALOG, null, null, 86.toBigInteger())
        val snapshot = ChatSnapshot(ChatFieldState.PRESENT, listOf(chat))
        assertEquals("Иван", ChatSync.enrich(snapshot, body, listOf(86.toBigInteger())).chats.single().title)
        assertNull(ChatSync.enrich(snapshot, body, listOf(3.toBigInteger())).chats.single().title)
        val directory = ParticipantDirectory({ _, _ -> error("seed only") })
        directory.seed(body)
        assertEquals("Иван", directory.entries.value["86"]?.name)
    }

    @Test fun reactionPageRestoresOwnAndOtherCountersAndClearsRemovedOnes() = runBlocking {
        val catalog = MessageCatalog { opcode, body ->
            assertEquals(180, opcode)
            assertEquals(num(4), body.fields["chatId"])
            assertEquals(Value.Array(listOf(num(1), num(2), num(3))), body.fields["messageIds"])
            fun counter(emoji: String, count: Long) =
                LocalContract.fields("reaction" to Value.Text(emoji), "count" to num(count))
            val mine = LocalContract.fields("counters" to Value.Array(listOf(counter("👍", 2), counter("🔥", 3))),
                "yourReaction" to Value.Text("👍"), "totalCount" to num(5))
            val other = LocalContract.fields("counters" to Value.Array(listOf(counter("🔥", 4))))
            LocalContract.fields("messagesReactions" to LocalContract.fields(
                "1" to mine, "2" to other, "3" to LocalContract.fields(), "4" to mine))
        }
        val page = catalog.reactionPage(Chat("4","Тест",""), listOf("1","1","2","3","0","-7","abc"))
        assertEquals("👍", page["1"]?.mine)
        assertEquals(mapOf("👍" to 2, "🔥" to 3), page["1"]?.counts)
        assertNull(page["2"]?.mine)
        assertEquals(mapOf("🔥" to 4), page["2"]?.counts)
        assertEquals(ReactionSummary(), page["3"])
        assertFalse("4" in page)
        val original = ConversationMessage("1", "8", 100L, "test", false, false, false)
        val cached = original.copy(extras = original.extras.copy(reactions = page.getValue("1")))
        assertEquals(cached, keepPreviewReactions(listOf(cached), listOf(original)).single())
        assertTrue(keepPreviewReactions(listOf(cached), listOf(original.copy(removed = true)))
            .single().extras.reactions.counts.isEmpty())
    }

    @Test fun historyIsShortLivedAndNeverRestoresDraftOrEdit() {
        var time = 0L
        val cache = RecentHistory { time }
        val state = ConversationState(Chat("12","Тест",""), status = ConversationStatus.Ready,
            messages = List(52) { ConversationMessage("$it", "9", 100L + it, "abc", false, false, false) })
        cache.remember(state)
        assertEquals(20, cache.get("12").size)
        assertEquals("51", cache.get("12").last().id)
        assertTrue(cache.get("22").isEmpty())
        cache.remember(state.copy(messages = emptyList()))
        assertTrue(cache.get("12").isEmpty())
        cache.remember(state)
        time = 180001
        assertTrue(cache.get("12").isEmpty())
        cache.remember(state)
        cache.clear()
        assertTrue(cache.get("12").isEmpty())
    }

    @Test fun forwardedVoiceAndVideoStayPlayable() {
        val audio = LocalContract.fields("_type" to Value.Text("AUDIO"), "audioId" to num(24),
            "duration" to num(17494), "token" to Value.Text("test"))
        val video = LocalContract.fields("_type" to Value.Text("VIDEO"), "videoId" to num(25),
            "duration" to num(56000))
        val row = mapOf("link" to LocalContract.fields("type" to Value.Text("FORWARD"),
            "message" to LocalContract.fields("attaches" to Value.Array(listOf(audio, video)))))
        val attachments = MessageContentParser.parse(row).attachments
        val voice = attachments.first() as ChatAttachment.Audio
        assertEquals("0:17", mediaTime(voice.durationMs()))
        assertEquals(num(24), ChatMedia.request("33", "48", voice).fields["audioId"])
        assertEquals(num(25), ChatMedia.request("33", "48", attachments.last()).fields["videoId"])
    }

    @Test fun realWavePreservesPeaksAndSkipsInvalidSamples() {
        val wave = byteArrayOf(0, 127, 9, 15, 31, 64)
        val fields = LocalContract.fields("_type" to Value.Text("AUDIO"), "audioId" to num(24),
            "wave" to Value.Binary(wave))
        fun parse(voice: Value.Object) = MessageContentParser.parse(mapOf(
            "attaches" to Value.Array(listOf(voice)))).attachments.single() as ChatAttachment.Audio
        val voice = parse(fields)
        assertArrayEquals(wave, voice.wave)
        val bars = voiceLevels(voice.wave!!, 3)
        assertEquals(1f, bars[0], .01f)
        assertEquals(.12f, bars[1], .01f)
        assertEquals(.50f, bars[2], .01f)
        assertNull(parse(Value.Object(fields.fields + ("wave" to Value.Binary(ByteArray(1025))))).wave)
        assertEquals(0, voiceLevels(byteArrayOf(), 12).size)
        assertEquals(128, voiceLevels(wave, 500).size)
    }

    @Test fun cachedVideoReadsSpanBlocksAndRecoverFromFailedNetworkReads() {
        val data = ByteArray(17) { it.toByte() }
        val requests = mutableListOf<Long>()
        var fail = true
        val cache = VideoBlocks(data.size.toLong(), 4, 2) { start, block ->
            requests.add(start)
            if (fail) { fail = false; throw java.io.IOException() }
            data.copyInto(block, 0, start.toInt(), start.toInt() + block.size)
        }
        val target = ByteArray(10)
        assertThrows(java.io.IOException::class.java) { cache.read(0, target, 0, 1) }
        assertEquals(6, cache.read(2, target, 1, 6))
        assertArrayEquals(data.sliceArray(2..7), target.sliceArray(1..6))
        assertEquals(2, cache.read(1, target, 0, 2))
        assertEquals(listOf(0L, 0L, 4L), requests)
        assertEquals(3, cache.read(14, target, 0, 7))
        assertEquals(-1, cache.read(17, target, 0, 7))
        assertArrayEquals(data.sliceArray(14..16), target.sliceArray(0..2))
        cache.read(0, target, 0, 1)
        assertEquals(listOf(0L, 0L, 4L, 12L, 16L, 0L), requests)
    }

    @Test fun videoRangesRequireAnExactOffsetAndConsistentLength() {
        assertEquals(17L, PlaybackSource.rangeSize("bytes 4-16/17", 4, 13))
        assertEquals(17L, PlaybackSource.rangeSize("bytes 0-16/17", 0, -1))
        assertNull(PlaybackSource.rangeSize("bytes 5-16/17", 4, 12))
        assertNull(PlaybackSource.rangeSize("bytes 4-16/17", 4, 14))
        assertNull(PlaybackSource.rangeSize("bytes 4-11/17", 4, 8))
        assertNull(PlaybackSource.rangeSize("bytes 0-16/*", 0, -1))
        assertNull(PlaybackSource.rangeSize(null, 0, -1))
    }

    @Test fun signedLinksAreLimitedToTheCorrectMediaService() {
        val mp4 = "https://maxvd207.okcdn.ru/a.mp4"
        val body = LocalContract.fields("EXTERNAL" to Value.Text("https://m.ok.ru/123"), "MP4_720" to Value.Text(mp4))
        assertEquals(mp4, ChatMedia.select(body, false))
        assertNull(ChatMedia.select(body, true))
        assertTrue(ChatMedia.allowed("https://a2.oneme.ru/clip", true))
        for (link in listOf("https://a.oneme.ru.other.org/x", "http://a2.oneme.ru", "https://a.oneme.ru:8443",
            "https://a.oneme.ru@localhost", "https://a.oneme.ru/#bad", "https://127.0.0.1/")) {
            assertFalse(ChatMedia.allowed(link, true))
        }
    }
}
