package mica.android

import org.junit.Assert.*
import org.junit.Test

class LocalMessageSearchTest {
    @Test fun exactNormalChatRestoresAnOpenPaneAndItsQuery() {
        val search = LocalMessageSearch.open().withQuery("  Семён Петров ")
        val restored = LocalMessageSearch.restoreForChat("chat", search.saveForChat("chat"))
        assertEquals(search, restored)
        val blank = LocalMessageSearch.open()
        assertEquals(blank, LocalMessageSearch.restoreForChat("chat", blank.saveForChat("chat")))
    }

    @Test fun anotherChatOrAnotherPaneCannotRestoreTheQuery() {
        val saved = LocalMessageSearch.open().withQuery("исходный запрос").saveForChat("chat-a")
        assertNull(LocalMessageSearch.restoreForChat("chat-b", saved))
        assertNull(LocalMessageSearch.restoreForChat("chat-a", listOf("delayed", "chat-a", "исходный запрос")))
        assertNull(LocalMessageSearch.restoreForChat("chat-a", listOf("pinned", "chat-a", "исходный запрос")))
        assertNull(LocalMessageSearch.restoreForChat("chat-a", saved + "extra"))
        assertNull(LocalMessageSearch.restoreForChat("chat-a", saved.dropLast(1)))
    }

    @Test fun closingDiscardsTheQueryAndTheNextOpenStartsEmpty() {
        val closed = LocalMessageSearch.Closed
        assertTrue(closed.saveForChat("chat").isEmpty())
        assertNull(LocalMessageSearch.restoreForChat("chat", closed.saveForChat("chat")))
        assertSame(closed, closed.withQuery("late input from closed pane"))
        assertEquals("", LocalMessageSearch.open().query)
    }

    @Test fun restoredTextAloneCannotStartFullHistoryLookup() {
        val saved = LocalMessageSearch.open().withQuery("важное сообщение").saveForChat("chat")
        assertEquals("важное сообщение", LocalMessageSearch.restoreForChat("chat", saved)?.query)
        assertFalse(shouldStartMessageLookup(normal = true, attempt = 0))
        assertTrue(shouldStartMessageLookup(normal = true, attempt = 1))
        assertTrue(shouldStartMessageLookup(normal = false, attempt = 0))
    }

    @Test fun savedAndLiveQueryRemainWithinTheExistingInputLimit() {
        val text = "а".repeat(300)
        val saved = LocalMessageSearch.open().saveForChat("chat").dropLast(1) + text
        assertEquals(text.take(256), LocalMessageSearch.open().withQuery(text).query)
        assertEquals(text.take(256), LocalMessageSearch.restoreForChat("chat", saved)?.query)
    }
}
