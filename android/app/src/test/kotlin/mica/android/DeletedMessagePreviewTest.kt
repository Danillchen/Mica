package mica.android

import org.junit.Assert.*
import org.junit.Test

class DeletedMessagePreviewTest {
    @Test fun localAndUnknownConfirmationsBlockAttachmentCaptureOnReplay() {
        val previews = DeletedMessagePreview()
        assertFalse(previews.isTerminal("a", "local"))
        previews.discard("a", "local")
        assertTrue(previews.isTerminal("a", "local"))
        assertNull(previews.observeRemoval("a", "other"))
        assertTrue(previews.isTerminal("a", "other"))
        assertFalse(previews.isTerminal("b", "local"))
    }

    @Test fun onlyPreviouslySeenIncomingTextBecomesVisibleAfterConfirmedRemoval() {
        val previews = DeletedMessagePreview()
        previews.observeLive("a", "1", incoming = true, text = "Входящее")
        previews.observeLive("a", "2", incoming = false, text = "Исходящее")
        previews.observeLive("a", "3", incoming = true, text = null)
        assertTrue(previews.snapshot().isEmpty())
        assertNull(previews.observeRemoval("a", "2"))
        assertNull(previews.observeRemoval("a", "3"))
        assertEquals("Входящее", previews.observeRemoval("a", "1"))
        assertEquals("Входящее", previews.textFor("a", "1"))
        assertEquals(mapOf(("a" to "1") to "Входящее"), previews.snapshot())
    }

    @Test fun scopeIsTheExactChatAndMessageId() {
        val previews = DeletedMessagePreview()
        previews.observeLive("a", "1", true, "Чат А")
        previews.observeLive("b", "1", true, "Чат Б")
        previews.observeLive("a", "10", true, "Другое сообщение")
        assertEquals("Чат А", previews.observeRemoval("a", "1"))
        assertNull(previews.textFor("b", "1"))
        assertNull(previews.textFor("a", "10"))
        assertEquals("Чат Б", previews.observeRemoval("b", "1"))
    }

    @Test fun staleLiveRowsNeverRefillOrRewriteATerminalKey() {
        val previews = DeletedMessagePreview()
        assertNull(previews.observeRemoval("a", "not-seen"))
        previews.observeLive("a", "not-seen", true, "Запоздалый ряд")
        assertNull(previews.observeRemoval("a", "not-seen"))
        previews.observeLive("a", "seen", true, "Последний входящий текст")
        assertEquals("Последний входящий текст", previews.observeRemoval("a", "seen"))
        previews.observeLive("a", "seen", true, "Запоздалая редакция")
        assertEquals("Последний входящий текст", previews.observeRemoval("a", "seen"))
    }

    @Test fun boundedTextCachesDoNotRemoveTerminalProtection() {
        val previews = DeletedMessagePreview(maxIncoming = 1, maxPreviews = 1)
        previews.observeLive("a", "old", true, "Вытеснен")
        previews.observeLive("a", "first", true, "Первое")
        assertNull(previews.observeRemoval("a", "old"))
        assertEquals("Первое", previews.observeRemoval("a", "first"))
        previews.observeLive("a", "second", true, "Второе")
        assertEquals("Второе", previews.observeRemoval("a", "second"))
        assertNull(previews.textFor("a", "first"))
        previews.observeLive("a", "first", true, "Запоздалый ряд")
        assertNull(previews.observeRemoval("a", "first"))
        assertEquals(mapOf(("a" to "second") to "Второе"), previews.snapshot())
    }

    @Test fun disablingOrResettingClearsAllPriorText() {
        val previews = DeletedMessagePreview()
        previews.observeLive("a", "live", true, "Входящее")
        previews.observeLive("a", "removed", true, "Удалённое")
        previews.observeRemoval("a", "removed")
        previews.setEnabled(false)
        assertTrue(previews.snapshot().isEmpty())
        assertNull(previews.textFor("a", "removed"))
        previews.observeLive("a", "off", true, "Во время выключения")
        previews.setEnabled(true)
        assertNull(previews.observeRemoval("a", "live"))
        assertNull(previews.observeRemoval("a", "off"))
        previews.observeLive("b", "new", true, "Новый сеанс")
        previews.reset()
        assertNull(previews.observeRemoval("b", "new"))
        assertTrue(previews.snapshot().isEmpty())
    }

    @Test fun discardingLocallyDropsBothPreparedAndAlreadyVisiblePreviews() {
        val previews = DeletedMessagePreview()
        previews.observeLive("a", "live", true, "До удаления")
        previews.discard("a", "live")
        previews.observeLive("a", "live", true, "Запоздалый ряд")
        assertNull(previews.observeRemoval("a", "live"))
        previews.observeLive("a", "shown", true, "Видимый текст")
        previews.observeRemoval("a", "shown")
        previews.discard("a", "shown")
        assertNull(previews.textFor("a", "shown"))
        assertNull(previews.observeRemoval("a", "shown"))
        assertTrue(previews.snapshot().isEmpty())
    }

    @Test fun togglingCannotRestoreStaleCopiesOfRowsDeletedWhileEitherSettingWasActive() {
        val previews = DeletedMessagePreview()
        previews.observeLive("a", "on", true, "Было видно")
        previews.observeRemoval("a", "on")
        previews.setEnabled(false)
        previews.observeRemoval("a", "off")
        previews.discard("a", "local")
        previews.setEnabled(true)
        for (id in listOf("on", "off", "local")) {
            previews.observeLive("a", id, true, "Запоздалый ряд")
            assertNull(previews.observeRemoval("a", id))
        }
        assertTrue(previews.snapshot().isEmpty())
    }

    @Test fun tombstoneOverflowDoesNotMakeOldIdsEligibleAgain() {
        val previews = DeletedMessagePreview(maxTombstones = 1)
        previews.observeLive("a", "first", true, "Сохраняется")
        previews.observeRemoval("a", "first")
        previews.observeLive("a", "second", true, "Не поместится")
        assertNull(previews.observeRemoval("a", "second"))
        previews.observeLive("b", "third", true, "Блокируется до сброса")
        assertNull(previews.observeRemoval("b", "third"))
        assertEquals("Сохраняется", previews.textFor("a", "first"))
        previews.reset()
        previews.observeLive("b", "new-session", true, "После сброса")
        assertEquals("После сброса", previews.observeRemoval("b", "new-session"))
    }

    @Test fun lastLiveTextWinsBeforeDeletionAndTruncationDoesNotSplitEmoji() {
        val previews = DeletedMessagePreview(maxTextChars = 4)
        previews.observeLive("a", "1", true, "старое")
        previews.observeLive("a", "1", true, "abc😀")
        assertEquals("abc", previews.observeRemoval("a", "1"))
        previews.observeLive("a", "2", true, "текст")
        previews.observeLive("a", "2", true, "  ")
        assertNull(previews.observeRemoval("a", "2"))
    }
}
