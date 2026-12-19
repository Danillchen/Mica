package mica.android

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class PhotoOrientationTest {
    @Test fun preservesAllEightExifCases() {
        val expected = listOf(
            0 to false, 0 to true, 180 to false, 180 to true,
            90 to true, 90 to false, 270 to true, 270 to false
        )
        expected.forEachIndexed { index, (degrees, mirrored) ->
            assertEquals(
                "EXIF " + (index + 1),
                PhotoOrientation(degrees, mirrored),
                PhotoOrientation.fromExif(index + 1)
            )
        }
    }

    @Test fun unknownOrientationKeepsOriginalFrame() {
        for (invalid in listOf(-1, 0, 9, Int.MAX_VALUE)) {
            assertEquals(PhotoOrientation(), PhotoOrientation.fromExif(invalid))
        }
    }

    @Test fun readsJpegOnMinimumSdkAndPngOrWebpWhenPlatformSupportsThem() {
        assertEquals(PhotoOrientation(90), PhotoOrientation.forPreview("image/jpeg", 26) { 6 })
        for (mime in listOf("image/png", "image/webp")) {
            assertEquals(PhotoOrientation(90), PhotoOrientation.forPreview(mime, 30) { 6 })
            assertEquals(PhotoOrientation(270, reflectX = true), PhotoOrientation.forPreview(mime, 36) { 7 })
        }
    }

    @Test fun olderPlatformAndUnsupportedMimeDoNotAttemptToReadMetadata() {
        for (mime in listOf("image/png", "image/webp")) {
            assertEquals(PhotoOrientation(), PhotoOrientation.forPreview(mime, 29) { error("must not read") })
        }
        assertEquals(PhotoOrientation(), PhotoOrientation.forPreview("image/gif", 36) { error("must not read") })
        assertEquals(PhotoOrientation(), PhotoOrientation.forPreview(null, 36) { error("must not read") })
    }

    @Test fun missingOrUnreadableMetadataRetainsUntransformedPreview() {
        assertEquals(PhotoOrientation(), PhotoOrientation.forPreview("image/png", 30) { null })
        assertEquals(PhotoOrientation(), PhotoOrientation.forPreview("image/webp", 30) { 9 })
        assertEquals(PhotoOrientation(), PhotoOrientation.forPreview("image/png", 30) { throw IOException() })
        assertEquals(PhotoOrientation(), PhotoOrientation.forPreview("image/webp", 30) { throw SecurityException() })
        assertEquals(PhotoOrientation(), PhotoOrientation.forPreview("image/png", 30) { throw IllegalArgumentException() })
    }

    @Test fun cancellationIsNotTreatedAsMetadataFailure() {
        val cancellation = CancellationException("preview disposed")
        val caught = assertThrows(CancellationException::class.java) {
            PhotoOrientation.forPreview("image/webp", 30) { throw cancellation }
        }
        assertSame(cancellation, caught)
    }
}
