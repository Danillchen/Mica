package mica.android

import mica.network.ChatSend
import mica.network.TextMark
import org.junit.Assert.*
import org.junit.Test

class ComposerEmojiPresentationTest {
    @Test fun replacementUsesTheSelectedRangeForFormattingAndCursor() {
        val draft = "abc abc"
        val mark = TextMark("LINK", 4, 3, url = "https://example.test")
        val edited = insertComposerEmoji(draft, draft, 3, 0, "👩‍💻") as ComposerEmojiInsertion.Applied

        assertEquals("👩‍💻 abc", edited.text)
        assertEquals("👩‍💻".length, edited.cursor)
        val moved = adjustMarks(draft, edited.text, listOf(mark), edited.hint).single()
        assertEquals(edited.cursor + 1, moved.from)
        assertEquals("abc", edited.text.substring(moved.from, moved.end))
        assertEquals(mark.url, moved.url)
    }

    @Test fun draftAcceptsUnicodeWithoutBypassingTheExistingSendByteLimit() {
        val exact = "я".repeat(2046)
        val fits = insertComposerEmoji(exact, exact, exact.length, exact.length, "🙂")
            as ComposerEmojiInsertion.Applied
        assertEquals(4096, fits.text.toByteArray(Charsets.UTF_8).size)
        assertTrue(ChatSend.validText(fits.text))

        val draft = "я".repeat(2048)
        assertTrue(ChatSend.validText(draft))
        val edited = insertComposerEmoji(draft, draft, draft.length, draft.length, "🙂")
            as ComposerEmojiInsertion.Applied
        assertEquals(2050, edited.text.length)
        assertFalse(ChatSend.validText(edited.text))
    }
}
