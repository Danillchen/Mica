package mica.android

import java.net.InetAddress
import mica.protocol.PacketCodec
import mica.protocol.PacketException
import mica.protocol.Limits
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HardeningTests {
    @get:Rule val folder = TemporaryFolder()

    @Test fun mediaRejectsNonPublicAndReservedAddresses() {
        for (ip in listOf("0.1.2.3", "127.0.0.1", "10.0.0.1", "169.254.169.254",
            "192.168.1.1", "100.64.0.1", "192.0.2.1", "198.18.0.1", "224.0.0.1", "::1")) {
            assertFalse(ip, isPublicMediaAddress(InetAddress.getByName(ip)))
        }
        assertTrue(isPublicMediaAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test fun filenamesRemoveSeparatorsAndFormattingAndBlockExecutables() {
        assertEquals("folder_report_.pdf", safeAttachmentDisplayName("folder/report\u202e.pdf"))
        assertEquals("Вложение", safeAttachmentDisplayName("..."))
        assertFalse(canOpenAttachment("document.PDF.apk"))
        assertFalse(canOpenAttachment("script.sh"))
        val longName = safeAttachmentDisplayName("a".repeat(220) + ".apk")
        assertTrue(longName.endsWith(".apk") && longName.length <= 200)
        assertFalse(canOpenAttachment(longName))
        assertTrue(canOpenAttachment("report.xlsx"))
    }

    @Test fun quotaProtectsInFlightAndRecentlyOpenedFilesAndLeavesOtherDirectories() {
        val cacheDir = folder.newFolder("mica-attachments").canonicalFile
        val outside = folder.newFile("exported.pdf").apply { writeText("exported") }
        var now = 100L
        val cache = DocumentCacheQuota(cacheDir, 10) { now }
        val lease = checkNotNull(cache.reserve(7))
        val partial = java.io.File(cacheDir, "test.part").apply { writeBytes(ByteArray(4)) }
        assertNull(cache.reserve(4))
        assertFalse(cache.clear())
        assertTrue(partial.exists())
        lease.close()
        lease.close()
        assertTrue(cache.clear())
        val opened = java.io.File(cacheDir, "opened.bin").apply { writeBytes(ByteArray(4)) }
        cache.retain(opened)
        assertFalse(cache.clear())
        assertNull(cache.reserve(7))
        now += 16 * 60_000
        checkNotNull(cache.reserve(7)).close()
        assertFalse(opened.exists())
        assertTrue(outside.exists())
    }

    @Test fun rejectsTruncatedAndOversizedPackets() {
        assertThrows(PacketException::class.java) { PacketCodec.decode(ByteArray(3)) }
        assertThrows(PacketException::class.java) { PacketCodec.decode(ByteArray(Limits.PACKET + 1)) }
    }
}
