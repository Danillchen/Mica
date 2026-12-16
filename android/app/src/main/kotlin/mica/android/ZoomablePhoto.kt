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
import kotlin.math.min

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

    fun clampOffset(
        position: Offset,
        zoom: Float
    ): Offset {

        if (
            viewport.width <= 0 ||
            viewport.height <= 0 ||
            zoom <= 1f
        ) return Offset.Zero

        val fit = min(
            viewport.width.toFloat() /
                bitmap.width.toFloat(),
            viewport.height.toFloat() /
                bitmap.height.toFloat()
        )

        val imageWidth =
            bitmap.width * fit * zoom

        val imageHeight =
            bitmap.height * fit * zoom

        val maxX = (
            (imageWidth - viewport.width) / 2f
        ).coerceAtLeast(0f)

        val maxY = (
            (imageHeight - viewport.height) / 2f
        ).coerceAtLeast(0f)

        return Offset(
            position.x.coerceIn(-maxX, maxX),
            position.y.coerceIn(-maxY, maxY)
        )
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

                    onTap = { tap ->

                        val currentBitmap = latestBitmap

                        val fit = min(
                            size.width.toFloat() /
                                currentBitmap.width,
                            size.height.toFloat() /
                                currentBitmap.height
                        )

                        val halfWidth =
                            currentBitmap.width *
                                fit * scale / 2f

                        val halfHeight =
                            currentBitmap.height *
                                fit * scale / 2f

                        val centerX =
                            size.width / 2f + offset.x

                        val centerY =
                            size.height / 2f + offset.y

                        val insideImage =
                            tap.x >= centerX - halfWidth &&
                            tap.x <= centerX + halfWidth &&
                            tap.y >= centerY - halfHeight &&
                            tap.y <= centerY + halfHeight

                        if (!insideImage) {
                            latestBackgroundCallback()
                        }
                    },

                    onDoubleTap = { tap ->

                        if (scale > 1f) {

                            updateTransform(
                                1f,
                                Offset.Zero
                            )

                        } else {

                            val target = 2.5f

                            val center = Offset(
                                size.width / 2f,
                                size.height / 2f
                            )

                            val position =
                                (center - tap) *
                                    (target - 1f)

                            updateTransform(
                                target,
                                position
                            )
                        }
                    }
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