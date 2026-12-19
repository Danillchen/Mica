package mica.android

import org.junit.Assert.*
import org.junit.Test

class FullMessageClipboardTest {
    private val estimate = "https://example.test/legal?ref=%22estimate%22&rev=3"

    private fun copy(vararg messages: FullMessageClipboardSource) = fullMessageClipboard(messages.toList()) { it == estimate }

    @Test fun titledLinkKeepsItsAddressWithoutChangingThePlainFallback() {
        val text = "См. Смета"
        val result = checkNotNull(copy(FullMessageClipboardSource(text, listOf(FullMessageClipboardLink(4, 9, estimate)))))
        assertEquals(text, result.plainText)
        assertEquals(listOf(FullMessageClipboardLink(4, 9, estimate)), result.links)
        assertFalse(estimate in result.plainText)
        assertTrue("<a href=\"https://example.test/legal?ref=%22estimate%22&amp;rev=3\">Смета</a>" in
            checkNotNull(result.htmlText))
    }

    @Test fun preservesMessageOrderAndExactPlainWhitespaceWhileEscapingHtml() {
        val linked = "  <Смета & 'договор'>\r\n\t"
        val label = "<Смета & 'договор'>"
        val second = "подпись к фото\n"
        val result = checkNotNull(copy(
            FullMessageClipboardSource(linked, listOf(FullMessageClipboardLink(2, 2 + label.length, estimate))),
            FullMessageClipboardSource("\t ", emptyList()),
            FullMessageClipboardSource(second, emptyList())
        ))
        assertEquals("$linked\n$second", result.plainText)
        val html = checkNotNull(result.htmlText)
        assertTrue("&lt;Смета &amp; &#39;договор&#39;&gt;</a><br>\t<br>подпись к фото<br>" in html)
        assertFalse("<Смета" in html)
    }

    @Test fun ignoredUntrustedSchemesAndInvalidRangesProducePlainTextOnly() {
        val text = "😀 Смета"
        val input = FullMessageClipboardSource(text, listOf(
            FullMessageClipboardLink(1, 2, estimate), // Starts in the middle of the emoji.
            FullMessageClipboardLink(0, 1, estimate), // Ends in the middle of the emoji.
            FullMessageClipboardLink(2, 99, estimate),
            FullMessageClipboardLink(3, text.length, "java&#115;cript:alert(1)"),
            FullMessageClipboardLink(3, text.length, "https://rejected.test/")
        ))
        assertEquals(FullMessageClipboard(text, null), copy(input))
        val htmlLike = FullMessageClipboardSource("Click", listOf(FullMessageClipboardLink(0, 5, "javascript:alert(1)")))
        assertEquals(FullMessageClipboard("Click", null), fullMessageClipboard(listOf(htmlLike)) { true })
    }

    @Test fun overlappingLinksKeepTextAndNeverCreateNestedAnchors() {
        val result = checkNotNull(copy(FullMessageClipboardSource("ABCDEF", listOf(
            FullMessageClipboardLink(0, 4, estimate), FullMessageClipboardLink(2, 6, estimate)
        ))))
        assertEquals("ABCDEF", result.plainText)
        val html = checkNotNull(result.htmlText)
        assertTrue(">ABCD</a>EF" in html)
        assertEquals(1, Regex("<a ").findAll(html).count())
        assertEquals(listOf(FullMessageClipboardLink(0, 4, estimate)), result.links)
    }

    @Test fun styledRangesUseOriginalUtf16OffsetsAcrossMessageSeparatorsAndWhitespace() {
        val firstLabel = "Смета"
        val first = " 😀\t  $firstLabel\r\n"
        val secondLabel = "🧾 Договор"
        val second = "\t$secondLabel  \n"
        val firstStart = first.indexOf(firstLabel)
        val secondStart = second.indexOf(secondLabel)
        val result = checkNotNull(copy(
            FullMessageClipboardSource(first, listOf(FullMessageClipboardLink(firstStart, firstStart + firstLabel.length, estimate))),
            FullMessageClipboardSource("\t  \r\n", emptyList()),
            FullMessageClipboardSource(second, listOf(FullMessageClipboardLink(secondStart, secondStart + secondLabel.length, estimate)))
        ))

        assertEquals("$first\n$second", result.plainText)
        assertEquals(listOf(firstStart, first.length + 1 + secondStart), result.links.map { it.from })
        assertEquals(listOf(firstLabel, secondLabel), result.links.map { result.plainText.substring(it.from, it.end) })
        assertEquals(listOf(estimate, estimate), result.links.map { it.url })
        assertEquals(2, Regex("<a ").findAll(checkNotNull(result.htmlText)).count())
    }

    @Test fun ordinaryCaptionAndOversizedSelectionKeepTheirExactPlainPayload() {
        val caption = "  Обычная подпись\n@Анна  "
        assertEquals(FullMessageClipboard(caption, null), copy(FullMessageClipboardSource(caption, emptyList())))
        assertNull(copy(FullMessageClipboardSource("\n ", emptyList())))
        val huge = "x".repeat(65_537)
        assertEquals(FullMessageClipboard(huge, null),
            copy(FullMessageClipboardSource(huge, listOf(FullMessageClipboardLink(0, 3, estimate)))))
    }

    @Test fun repeatedLongUrlsFallBackBeforeRichClipboardOvergrowsPlainText() {
        val url = "https://example.test/" + "a".repeat(2_000)
        val text = "x".repeat(64)
        val source = FullMessageClipboardSource(text, text.indices.map { FullMessageClipboardLink(it, it + 1, url) })
        assertEquals(FullMessageClipboard(text, null), fullMessageClipboard(listOf(source)) { it == url })
    }
}
