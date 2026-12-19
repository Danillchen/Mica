package mica.android

import org.junit.Assert.*
import org.junit.Test

class ChatListQueryTest {
    @Test fun copiedUnicodeSpacesSeparateWordsLikeNormalSpaces() {
        val title = "Семён Петров"
        for (space in listOf(" ", "\t", "\u00A0", "\u2003", "\u2007", "\u2009", "\u202F")) {
            assertTrue("space U+${space.single().code.toString(16)}", ChatListQuery("семен${space}петров").matchesTitle(title))
        }
        assertFalse(ChatListQuery("семен\u202fиванов").matchesTitle(title))
    }

    @Test fun composedAndDecomposedYoMatchWithOrWithoutDotsInBothDirections() {
        val composed = "Семён Петров"
        val decomposed = "Семе\u0308н Петров"
        assertTrue(ChatListQuery(decomposed).matchesTitle(composed))
        assertTrue(ChatListQuery(composed).matchesTitle(decomposed))
        assertTrue(ChatListQuery("СЕМЕН").matchesTitle(decomposed))
        assertTrue(ChatListQuery("СЕМЁН").matchesTitle("Семен Петров"))
    }

    @Test fun emptyTermsMatchAllAndFilteringKeepsExistingOrder() {
        val titles = listOf("Петров Семён", "Семён Иванов", "Семён Петров")
        val blank = ChatListQuery(" \t\u00A0\u202F")
        assertTrue(blank.isEmpty)
        assertEquals(titles, titles.filter(blank::matchesTitle))
        assertEquals(listOf(titles[0], titles[2]), titles.filter(ChatListQuery("петров семён")::matchesTitle))
    }

    @Test fun canonicalNormalizationDoesNotStripUnrelatedAccents() {
        assertTrue(ChatListQuery("Cafe\u0301").matchesTitle("Café"))
        assertFalse(ChatListQuery("Cafe").matchesTitle("Café"))
    }
}
