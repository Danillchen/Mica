package mica.android

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewTests {
    @Test fun titleTracksState() {
        assertEquals("Подключение…", ChatScreen().connection.title)
        assertEquals("Нет соединения", Connection.Offline.title)
        assertEquals("Mica", Connection.Ready.title)
    }

    @Test fun searchIgnoresCaseAndKeepsLongNames() {
        val title = "Очень длинное название группового диалога для проверки"
        val chats = listOf(Chat("1", title, "12:00"), Chat("2", "Избранное", "11:00"))
        assertEquals(listOf(title), chats.matching(" ДЛИННОЕ ").map(Chat::title))
        assertEquals(chats, chats.matching(" "))
    }
}
