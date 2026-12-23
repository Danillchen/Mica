package mica.android

import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class PhotoExportTest {
    @Test fun retainExactBytesAndUseOnlyRecognizedImageExtensions() {
        val bytes = ByteArray(170_000) { (it % 203).toByte() }
        for ((mime, extension) in listOf("image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp")) {
            val photo = checkNotNull(PhotoExport.fromImage(bytes, mime))
            assertEquals("Mimp-photo.$extension", photo.name)
            val output = ByteArrayOutputStream()
            photo.write({}, { output })
            assertArrayEquals(bytes, output.toByteArray())
        }
        assertNull(PhotoExport.fromImage(bytes, "text/html"))
        assertNull(PhotoExport.fromImage(ByteArray(0), "image/png"))
    }

    @Test fun rejectExpiredSessionBeforeAndDuringExport() {
        val photo = checkNotNull(PhotoExport.fromImage(ByteArray(180_000), "image/png"))
        var opened = false
        assertThrows(CancellationException::class.java) {
            photo.write({ throw CancellationException() }) { opened = true; ByteArrayOutputStream() }
        }
        assertFalse(opened)
        val output = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            photo.write({ if (output.size() > 0) throw CancellationException() }) { output }
        }
        assertEquals(65536, output.size())
    }
}
