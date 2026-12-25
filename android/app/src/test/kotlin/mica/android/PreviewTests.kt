package mica.android

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewTests {
    @Test fun installationUsesDesktopProfile() {
        val device = java.util.UUID.randomUUID()
        val instance = java.util.UUID.randomUUID()
        val profile = installationProfile(device, instance)
        val fields = profile.userAgent(web = false).fields
        assertEquals(mica.protocol.Value.Text("DESKTOP"), fields["deviceType"])
        assertEquals(mica.protocol.Value.Text("Mimp"), fields["deviceName"])
        assertEquals(setOf("deviceType", "deviceName", "appVersion", "buildNumber", "locale",
            "deviceLocale", "timezone", "screen"), fields.keys)
        assertEquals(mica.protocol.Value.Text("1280x720"), fields["screen"])
        assertEquals(mica.protocol.Value.Text("UTC"), fields["timezone"])
        assertEquals("OKMessages/" + mica.network.MicaApplication.VERSION + " (DESKTOP; Mimp; 1280x720)", MIMP_MEDIA_AGENT)
        assertEquals(device, profile.installationId)
        assertEquals(instance, profile.instanceId)
    }

    @Test fun titleTracksState() {
        assertEquals("Подключение…", ChatScreen().connection.title)
        assertEquals("Нет соединения", Connection.Offline.title)
        assertEquals("Mimp", Connection.Ready.title)
    }

    @Test fun searchMatchesAllWordsInAnyOrderAndKeepsPinnedOrder() {
        val chats = listOf(
            Chat("7", "Семён Петров", "12:00", pinned = true),
            Chat("2", "Пётр Семёнов", "11:50"),
            Chat("3", "Петров", "11:40", preview = "Семён")
        )
        assertEquals(listOf("7", "2"), chats.matching(" ПЕТР   семён ").map(Chat::id))
        assertEquals(listOf("7"), chats.matching("семен\u00a0петров").map(Chat::id))
        assertEquals(emptyList<Chat>(), chats.matching("семён иванов"))
    }

    @Test fun searchIgnoresCaseAndKeepsLongNames() {
        val title = "Очень длинное название группового диалога для проверки"
        val chats = listOf(Chat("1", title, "12:00"), Chat("2", "Избранное", "11:00"))
        assertEquals(listOf(title), chats.matching(" ДЛИННОЕ ").map(Chat::title))
        assertEquals(chats, chats.matching(" "))
    }
}
