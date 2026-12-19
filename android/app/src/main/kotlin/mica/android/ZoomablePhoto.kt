package mica.android

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

@Composable
internal fun ZoomablePhoto(
    bitmap: Bitmap,
    modifier: Modifier = Modifier,
    onZoomChanged: (Boolean) -> Unit = {},
    onBackgroundTap: () -> Unit = {}
) {

    var scale by remember {
        mutableFloatStateOf(1f)
    }

    var offset by remember {
        mutableStateOf(Offset.Zero)
    }

    var viewport by remember {
        mutableStateOf(IntSize.Zero)
    }

    val latestZoomCallback by
        rememberUpdatedState(onZoomChanged)

    val latestBackgroundCallback by
        rememberUpdatedState(onBackgroundTap)

    val latestBitmap by
        rememberUpdatedState(bitmap)

    val image = remember(bitmap) {
        bitmap.asImageBitmap()
    }

    fun geometry(size: IntSize): PhotoViewportGeometry {
        val current = latestBitmap
        return PhotoViewportGeometry(size.width, size.height, current.width, current.height)
    }

    fun clampOffset(position: Offset, zoom: Float): Offset {
        if (zoom <= 1f) return Offset.Zero
        val image = geometry(viewport)
        val maxX = image.horizontalPanLimit(zoom)
        val maxY = image.verticalPanLimit(zoom)
        return Offset(position.x.coerceIn(-maxX, maxX), position.y.coerceIn(-maxY, maxY))
    }

    fun updateTransform(
        zoom: Float,
        position: Offset
    ) {

        scale = zoom.coerceIn(1f, 4f)

        if (scale <= 1.01f) {
            scale = 1f
            offset = Offset.Zero
        } else {
            offset = clampOffset(
                position,
                scale
            )
        }

        latestZoomCallback(scale > 1f)
    }

    fun handleTap(tap: Offset, size: IntSize, doubleTap: Boolean) {
        val image = geometry(size)
        when (image.tapAction(tap.x, tap.y, scale, offset.x, offset.y, doubleTap)) {
            PhotoTapAction.None -> Unit
            PhotoTapAction.Dismiss -> latestBackgroundCallback()
            PhotoTapAction.Fit -> updateTransform(1f, Offset.Zero)
            PhotoTapAction.ZoomIn -> {
                val target = 2.5f
                val center = Offset(size.width / 2f, size.height / 2f)
                updateTransform(target, (center - tap) * (target - 1f))
            }
        }
    }

    val transformState =
        rememberTransformableState {
            zoomChange, panChange, _ ->

            val newScale =
                (scale * zoomChange)
                    .coerceIn(1f, 4f)

            val ratio =
                newScale / scale

            updateTransform(
                newScale,
                offset * ratio + panChange
            )
        }

    LaunchedEffect(viewport, bitmap) {
        offset = clampOffset(offset, scale)
    }

    DisposableEffect(Unit) {
        onDispose {
            latestZoomCallback(false)
        }
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged {
                viewport = it
            }
            .pointerInput(Unit) {

                detectTapGestures(
                    onTap = { handleTap(it, size, doubleTap = false) },
                    onDoubleTap = { handleTap(it, size, doubleTap = true) }
                )
            }
            .transformable(
                state = transformState,
                canPan = { scale > 1f },
                lockRotationOnZoomPan = true
            ),
        contentAlignment = Alignment.Center
    ) {

        Image(
            bitmap = image,
            contentDescription = "Фотография",
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {

                    scaleX = scale
                    scaleY = scale

                    translationX = offset.x
                    translationY = offset.y
                },
            contentScale = ContentScale.Fit
        )
    }
}