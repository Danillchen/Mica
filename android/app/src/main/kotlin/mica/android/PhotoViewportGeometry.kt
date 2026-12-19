package mica.android

import kotlin.math.abs
import kotlin.math.min

internal enum class PhotoTapAction { None, Dismiss, ZoomIn, Fit }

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
