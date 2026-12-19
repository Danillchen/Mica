package mica.android

import kotlin.math.abs
import kotlin.math.min

internal enum class PhotoTapAction { None, Dismiss, ZoomIn, Fit }

internal data class PhotoViewportPan(val x: Float, val y: Float)

/** Image-relative position beneath the viewport center; unlike pixel offsets it survives rotation. */
@ConsistentCopyVisibility
internal data class PhotoZoomAnchor private constructor(val zoom: Float, val centerX: Float, val centerY: Float) {
    val isZoomed: Boolean get() = zoom > 1f

    fun saveForPage(pageIdentity: List<String>): List<String> =
        if (isZoomed && pageIdentity.isNotEmpty()) pageIdentity + listOf(zoom.toString(), centerX.toString(), centerY.toString())
        else emptyList()

    companion object {
        val Fit = PhotoZoomAnchor(1f, .5f, .5f)

        fun at(zoom: Float, centerX: Float, centerY: Float): PhotoZoomAnchor =
            if (!zoom.isFinite() || zoom <= 1.01f || !centerX.isFinite() || !centerY.isFinite()) Fit
            else PhotoZoomAnchor(zoom.coerceAtMost(4f), centerX.coerceIn(0f, 1f), centerY.coerceIn(0f, 1f))

        fun restoreForPage(pageIdentity: List<String>, saved: List<String>): PhotoZoomAnchor? {
            val size = pageIdentity.size
            if (size == 0 || saved.size != size + 3 || saved.take(size) != pageIdentity) return null
            val zoom = saved[size].toFloatOrNull()?.takeIf { it > 1.01f && it <= 4f } ?: return null
            val x = saved[size + 1].toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
            val y = saved[size + 2].toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
            return PhotoZoomAnchor(zoom, x, y)
        }
    }
}

/** Dimensions used by ContentScale.Fit before the centered graphics layer zoom and translation. */
internal class PhotoViewportGeometry(
    private val width: Int,
    private val height: Int,
    imageWidth: Int,
    imageHeight: Int
) {
    private val fit = if (width > 0 && height > 0 && imageWidth > 0 && imageHeight > 0) {
        min(width.toFloat() / imageWidth, height.toFloat() / imageHeight)
    } else 0f
    private val fittedWidth = imageWidth * fit
    private val fittedHeight = imageHeight * fit

    fun horizontalPanLimit(zoom: Float): Float = ((fittedWidth * zoom - width) / 2f).coerceAtLeast(0f)
    fun verticalPanLimit(zoom: Float): Float = ((fittedHeight * zoom - height) / 2f).coerceAtLeast(0f)

    fun anchorFor(zoom: Float, offsetX: Float, offsetY: Float): PhotoZoomAnchor {
        if (fit == 0f || !zoom.isFinite() || zoom <= 1.01f) return PhotoZoomAnchor.Fit
        val bounded = zoom.coerceAtMost(4f)
        val limitX = horizontalPanLimit(bounded)
        val limitY = verticalPanLimit(bounded)
        return PhotoZoomAnchor.at(bounded,
            .5f - offsetX.coerceIn(-limitX, limitX) / (fittedWidth * bounded),
            .5f - offsetY.coerceIn(-limitY, limitY) / (fittedHeight * bounded))
    }

    fun panFor(anchor: PhotoZoomAnchor): PhotoViewportPan {
        if (fit == 0f || !anchor.isZoomed) return PhotoViewportPan(0f, 0f)
        val limitX = horizontalPanLimit(anchor.zoom)
        val limitY = verticalPanLimit(anchor.zoom)
        return PhotoViewportPan(
            ((.5f - anchor.centerX) * fittedWidth * anchor.zoom).coerceIn(-limitX, limitX),
            ((.5f - anchor.centerY) * fittedHeight * anchor.zoom).coerceIn(-limitY, limitY)
        )
    }

    fun tapAction(x: Float, y: Float, zoom: Float, offsetX: Float, offsetY: Float, doubleTap: Boolean): PhotoTapAction {
        if (fit == 0f) return PhotoTapAction.None
        val insideImage = abs(x - width / 2f - offsetX) <= fittedWidth * zoom / 2f &&
            abs(y - height / 2f - offsetY) <= fittedHeight * zoom / 2f
        return when {
            !insideImage -> PhotoTapAction.Dismiss
            !doubleTap -> PhotoTapAction.None
            zoom > 1f -> PhotoTapAction.Fit
            else -> PhotoTapAction.ZoomIn
        }
    }
}
