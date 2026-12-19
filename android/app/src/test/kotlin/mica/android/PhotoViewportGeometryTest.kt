package mica.android

import org.junit.Assert.*
import org.junit.Test

class PhotoViewportGeometryTest {
    @Test fun eitherTapOnLetterboxDismissesInsteadOfZoomingThePhoto() {
        val widePhoto = PhotoViewportGeometry(200, 200, 400, 200)
        for (doubleTap in listOf(false, true)) {
            assertEquals(PhotoTapAction.Dismiss, widePhoto.tapAction(100f, 20f, 1f, 0f, 0f, doubleTap))
            assertEquals(PhotoTapAction.Dismiss, widePhoto.tapAction(100f, 180f, 1f, 0f, 0f, doubleTap))
        }
        val tallPhoto = PhotoViewportGeometry(200, 200, 200, 400)
        assertEquals(PhotoTapAction.Dismiss, tallPhoto.tapAction(20f, 100f, 1f, 0f, 0f, true))
    }

    @Test fun photoStillRespondsToDoubleTapButNotToSingleTap() {
        val photo = PhotoViewportGeometry(200, 200, 400, 200)
        assertEquals(PhotoTapAction.None, photo.tapAction(100f, 100f, 1f, 0f, 0f, false))
        assertEquals(PhotoTapAction.ZoomIn, photo.tapAction(100f, 100f, 1f, 0f, 0f, true))
        assertEquals(PhotoTapAction.Fit, photo.tapAction(100f, 100f, 3f, 0f, 0f, true))
    }

    @Test fun hitTestingUsesZoomedAndTranslatedPhotoNotOriginalBounds() {
        val photo = PhotoViewportGeometry(200, 200, 800, 200)
        val zoom = 2f
        val shift = photo.horizontalPanLimit(zoom)
        assertEquals(100f, shift, 0f)
        assertEquals(0f, photo.verticalPanLimit(zoom), 0f)
        assertEquals(PhotoTapAction.Fit, photo.tapAction(150f, 140f, zoom, shift, 0f, true))
        assertEquals(PhotoTapAction.Dismiss, photo.tapAction(150f, 20f, zoom, shift, 0f, true))
    }

    @Test fun zeroViewportDoesNotReactToInvalidTap() {
        val photo = PhotoViewportGeometry(0, 0, 400, 200)
        assertEquals(PhotoTapAction.None, photo.tapAction(0f, 0f, 1f, 0f, 0f, true))
    }
}
