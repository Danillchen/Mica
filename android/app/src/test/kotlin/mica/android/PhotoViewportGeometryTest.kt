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

    @Test fun rotatingTheViewportKeepsTheSameImagePointInsteadOfTheOldPixelOffset() {
        val portrait = PhotoViewportGeometry(400, 800, 400, 600)
        val landscape = PhotoViewportGeometry(800, 400, 400, 600)
        val anchor = portrait.anchorFor(4f, 120f, -180f)

        assertTrue(anchor.isZoomed)
        assertEquals(4f, anchor.zoom, 0f)
        val rotated = landscape.panFor(anchor)
        assertEquals(80f, rotated.x, .001f)
        assertEquals(-120f, rotated.y, .001f)
        val focusAfterRotation = landscape.anchorFor(anchor.zoom, rotated.x, rotated.y)
        assertEquals(anchor.centerX, focusAfterRotation.centerX, .001f)
        assertEquals(anchor.centerY, focusAfterRotation.centerY, .001f)
    }

    @Test fun clampsAtTheNewViewportEdgeWithoutForgettingTheOriginalFocalPoint() {
        val portrait = PhotoViewportGeometry(400, 800, 400, 600)
        val landscape = PhotoViewportGeometry(800, 400, 400, 600)
        val anchor = portrait.anchorFor(3f, 400f, -300f)
        assertEquals(0f, landscape.panFor(anchor).x, .001f)
        assertEquals(-200f, landscape.panFor(anchor).y, .001f)
        assertEquals(400f, portrait.panFor(anchor).x, .001f)
        assertEquals(-300f, portrait.panFor(anchor).y, .001f)
        assertEquals(PhotoViewportPan(0f, 0f), PhotoViewportGeometry(0, 0, 400, 600).panFor(anchor))
    }

    @Test fun storesOnlyAnActualZoomForTheExactAlbumOpeningAndPage() {
        val identity = listOf("photo-zoom-v1", "3", "message-7", "1", "photo-12", "photo-12")
        val anchor = PhotoZoomAnchor.at(2.5f, .4f, .65f)
        val saved = anchor.saveForPage(identity)
        assertEquals(identity.size + 3, saved.size)
        assertEquals(anchor, PhotoZoomAnchor.restoreForPage(identity, saved))
        assertNull(PhotoZoomAnchor.restoreForPage(identity.toMutableList().apply { set(1, "4") }, saved))
        assertNull(PhotoZoomAnchor.restoreForPage(identity.toMutableList().apply { set(3, "0") }, saved))
        assertNull(PhotoZoomAnchor.restoreForPage(identity.toMutableList().apply { set(4, "photo-13") }, saved))
        assertTrue(PhotoZoomAnchor.Fit.saveForPage(identity).isEmpty())
    }

    @Test fun rejectsMalformedOrUnboundedRestorationAndKeepsFitCentered() {
        val identity = listOf("same-page")
        for (transform in listOf(listOf("NaN", ".5", ".5"), listOf("Infinity", ".5", ".5"),
            listOf("4.01", ".5", ".5"), listOf("2.5", "NaN", ".5"), listOf("2.5", "-.1", ".5"),
            listOf("2.5", ".5", "1.1"), listOf("2.5", ".5"))) {
            assertNull(PhotoZoomAnchor.restoreForPage(identity, identity + transform))
        }
        val viewport = PhotoViewportGeometry(400, 800, 400, 600)
        assertEquals(PhotoZoomAnchor.Fit, viewport.anchorFor(1.01f, 120f, -180f))
        assertEquals(PhotoViewportPan(0f, 0f), viewport.panFor(PhotoZoomAnchor.Fit))
    }
}
