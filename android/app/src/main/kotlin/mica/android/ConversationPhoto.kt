package mica.android

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mica.network.ChatAttachment

private val photoGold = Color(0xFFF1C67B)
private val photoBackground = Color(0xFF24211D)
private val photoMuted = Color(0xFFC7BDB4)

private enum class PhotoLoadState {
    Waiting,
    Loading,
    Ready,
    Failed,
    Unavailable
}

@Composable
internal fun ConversationPhoto(
    attachment: ChatAttachment.Photo,
    modifier: Modifier = Modifier,
    allowNetwork: Boolean = false,
    forcedAspectRatio: Float? = null,
    imageContentScale: ContentScale = ContentScale.Fit,
    onOpen: (ChatAttachment.Photo) -> Unit = {}
) {

    val previewUrl = attachment.previewUrl
    val baseUrl = attachment.baseUrl

    val detectedAspect = remember(
        attachment.width,
        attachment.height
    ) {
        val width = attachment.width
        val height = attachment.height

        if (
            width != null &&
            height != null &&
            width > 0 &&
            height > 0
        ) {
            (width.toFloat() / height.toFloat())
                .coerceIn(0.65f, 2.0f)
        } else {
            1.33f
        }
    }

    val aspect =
        (forcedAspectRatio ?: detectedAspect)
            .coerceIn(0.65f, 2.0f)

    var retryVersion by remember(
        attachment.id,
        previewUrl,
        baseUrl
    ) {
        mutableIntStateOf(0)
    }

    var bitmap by remember(
        attachment.id,
        previewUrl,
        baseUrl
    ) {
        mutableStateOf<Bitmap?>(null)
    }

    var loadState by remember(
        attachment.id,
        previewUrl,
        baseUrl
    ) {
        mutableStateOf(PhotoLoadState.Waiting)
    }

    LaunchedEffect(
        attachment.id,
        previewUrl,
        baseUrl,
        retryVersion,
        allowNetwork
    ) {

        bitmap = null

        if (!allowNetwork) {
            loadState = PhotoLoadState.Waiting
            return@LaunchedEffect
        }

        val candidates = listOfNotNull(
            previewUrl,
            baseUrl
        ).distinct()

        if (candidates.isEmpty()) {
            loadState = PhotoLoadState.Unavailable
            return@LaunchedEffect
        }

        loadState = PhotoLoadState.Loading

        val cachedImage = candidates
            .firstNotNullOfOrNull {
                AttachmentImageLoader.cached(it)
            }

        if (cachedImage != null) {
            bitmap = cachedImage
            loadState = PhotoLoadState.Ready
            return@LaunchedEffect
        }

        for (url in candidates) {
            val loaded =
                AttachmentImageLoader.load(url)

            if (loaded != null) {
                bitmap = loaded
                loadState = PhotoLoadState.Ready
                return@LaunchedEffect
            }
        }

        loadState = PhotoLoadState.Failed
    }

    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = modifier
            .aspectRatio(aspect)
            .clip(shape)
            .background(photoBackground)
            .semantics {
                contentDescription = "Фотография"
            },
        contentAlignment = Alignment.Center
    ) {

        val image = bitmap

        when {

            loadState == PhotoLoadState.Ready &&
                image != null -> {

                val imageBitmap = remember(image) {
                    image.asImageBitmap()
                }

                Image(
                    bitmap = imageBitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable {
                            onOpen(attachment)
                        },
                    contentScale = imageContentScale
                )
            }

            loadState == PhotoLoadState.Loading -> {
                MicaLoadingIndicator(
                    diameter = 32.dp,
                    color = photoGold
                )
            }

            loadState == PhotoLoadState.Failed -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable {
                            retryVersion++
                        },
                    contentAlignment = Alignment.Center
                ) {
                    PhotoPlaceholder(
                        title = "Повторить загрузку",
                        color = photoGold
                    )
                }
            }

            loadState == PhotoLoadState.Unavailable -> {
                PhotoPlaceholder(
                    title = "Фото недоступно",
                    color = photoMuted
                )
            }

            else -> {
                PhotoPlaceholder(
                    title = "Фотография",
                    color = photoMuted
                )
            }
        }
    }
}

@Composable
private fun PhotoPlaceholder(
    title: String,
    color: Color
) {
    BasicText(
        text = title,
        modifier = Modifier.padding(16.dp),
        style = TextStyle(
            color = color,
            fontSize = 13.sp
        )
    )
}