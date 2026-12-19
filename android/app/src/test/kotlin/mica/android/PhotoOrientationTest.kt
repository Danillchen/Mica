package mica.android

import org.junit.Assert.assertEquals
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
}
