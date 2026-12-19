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
    zoomState: MutableState<PhotoZoomAnchor>,
    modifier: Modifier = Modifier,
    onZoomChanged: (Boolean) -> Unit = {},
    onBackgroundTap: () -> Unit = {}
) {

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

    fun updateTransform(
        zoom: Float,
        position: Offset,
        layout: PhotoViewportGeometry = geometry(viewport)
    ) {
        val previous = zoomState.value
        val next = layout.anchorFor(zoom, position.x, position.y)
        zoomState.value = next
        if (previous.isZoomed != next.isZoomed) latestZoomCallback(next.isZoomed)
    }

    fun handleTap(tap: Offset, size: IntSize, doubleTap: Boolean) {
        val layout = geometry(size)
        val anchor = zoomState.value
        val offset = layout.panFor(anchor)
        when (layout.tapAction(tap.x, tap.y, anchor.zoom, offset.x, offset.y, doubleTap)) {
            PhotoTapAction.None -> Unit
            PhotoTapAction.Dismiss -> latestBackgroundCallback()
            PhotoTapAction.Fit -> updateTransform(1f, Offset.Zero, layout)
            PhotoTapAction.ZoomIn -> {
                val target = 2.5f
                val center = Offset(size.width / 2f, size.height / 2f)
                updateTransform(target, (center - tap) * (target - 1f), layout)
            }
        }
    }

    val transformState =
        rememberTransformableState {
            zoomChange, panChange, _ ->

            val layout = geometry(viewport)
            val anchor = zoomState.value
            val pan = layout.panFor(anchor)
            val newScale =
                (anchor.zoom * zoomChange)
                    .coerceIn(1f, 4f)

            val ratio =
                newScale / anchor.zoom

            updateTransform(
                newScale,
                Offset(pan.x, pan.y) * ratio + panChange,
                layout
            )
        }

    DisposableEffect(zoomState) {
        // A restored zoom must lock the pager and swipe-to-dismiss just like a fresh zoom.
        latestZoomCallback(zoomState.value.isZoomed)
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
            .pointerInput(zoomState) {

                detectTapGestures(
                    onTap = { handleTap(it, size, doubleTap = false) },
                    onDoubleTap = { handleTap(it, size, doubleTap = true) }
                )
            }
            .transformable(
                state = transformState,
                canPan = { zoomState.value.isZoomed },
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

                    val anchor = zoomState.value
                    val offset = geometry(viewport).panFor(anchor)
                    scaleX = anchor.zoom
                    scaleY = anchor.zoom

                    translationX = offset.x
                    translationY = offset.y
                },
            contentScale = ContentScale.Fit
        )
    }
}
