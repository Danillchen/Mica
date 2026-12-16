package mica.android

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import mica.network.ChatAttachment

private val viewerGold =
    Color(0xFFF1C67B)

private val viewerMuted =
    Color(0xFFC7BDB4)

private enum class ViewerLoadState {
    Loading,
    Ready,
    Failed
}

@Composable
internal fun PhotoViewer(
    photos: List<ChatAttachment.Photo>,
    initialIndex: Int = 0,
    onDismiss: () -> Unit
) {

    if (photos.isEmpty()) return

    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(
            0,
            photos.lastIndex
        ),
        pageCount = { photos.size }
    )

    val zoomedPages = remember {
        mutableStateMapOf<Int, Boolean>()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Color.Black.copy(alpha = 0.42f)
                )
        ) {

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding(),
                beyondViewportPageCount = 1,
                userScrollEnabled =
                    photos.size > 1 &&
                    zoomedPages[pagerState.currentPage] != true,
                key = { index ->
                    "${photos[index].id}:$index"
                }
            ) { page ->

                ViewerImage(
                    photo = photos[page],
                    modifier = Modifier.fillMaxSize(),
                    onBackgroundTap = onDismiss,
                    onZoomChanged = { zoomed ->
                        if (zoomed) {
                            zoomedPages[page] = true
                        } else {
                            zoomedPages.remove(page)
                        }
                    }
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(
                        horizontal = 16.dp,
                        vertical = 10.dp
                    )
                    .align(Alignment.TopCenter)
            ) {

                ViewerCloseButton(
                    modifier = Modifier.align(
                        Alignment.CenterStart
                    ),
                    onClick = onDismiss
                )

                if (photos.size > 1) {

                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(CircleShape)
                            .background(
                                Color.Black.copy(
                                    alpha = 0.38f
                                )
                            )
                            .padding(
                                horizontal = 18.dp,
                                vertical = 10.dp
                            ),
                        contentAlignment =
                            Alignment.Center
                    ) {

                        BasicText(
                            text =
                                "${pagerState.currentPage + 1} из ${photos.size}",
                            style = TextStyle(
                                color = Color.White,
                                fontSize = 14.sp
                            )
                        )
                    }
                }
            }
        }
    }
}

// Compatibility with single-photo calls.

@Composable
internal fun PhotoViewer(
    photo: ChatAttachment.Photo,
    onDismiss: () -> Unit
) {
    PhotoViewer(
        photos = listOf(photo),
        initialIndex = 0,
        onDismiss = onDismiss
    )
}

@Composable
internal fun ViewerImage(
    photo: ChatAttachment.Photo,
    modifier: Modifier = Modifier,
    onZoomChanged: (Boolean) -> Unit = {},
    onBackgroundTap: () -> Unit = {}
) {

    var retryVersion by remember(
        photo.id,
        photo.baseUrl,
        photo.previewUrl
    ) {
        mutableIntStateOf(0)
    }

    var bitmap by remember(
        photo.id,
        photo.baseUrl,
        photo.previewUrl
    ) {
        mutableStateOf<Bitmap?>(null)
    }

    var loadState by remember(
        photo.id,
        photo.baseUrl,
        photo.previewUrl
    ) {
        mutableStateOf(
            ViewerLoadState.Loading
        )
    }

    LaunchedEffect(
        photo.id,
        photo.baseUrl,
        photo.previewUrl,
        retryVersion
    ) {

        loadState = ViewerLoadState.Loading

        val candidates = listOfNotNull(
            photo.baseUrl,
            photo.previewUrl
        ).distinct()

        // Display cached content immediately.

        bitmap = candidates
            .firstNotNullOfOrNull {
                AttachmentImageLoader.cached(it)
            }

        if (bitmap != null) {
            loadState = ViewerLoadState.Ready
        }

        // Prefer the original source URL.

        for (url in candidates) {

            val loaded =
                AttachmentImageLoader.load(url)

            if (loaded != null) {

                bitmap = loaded
                loadState = ViewerLoadState.Ready

                return@LaunchedEffect
            }
        }

        loadState =
            if (bitmap != null)
                ViewerLoadState.Ready
            else
                ViewerLoadState.Failed
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {

        val currentBitmap = bitmap

        if (currentBitmap != null) {

            ZoomablePhoto(
                bitmap = currentBitmap,
                modifier = Modifier.fillMaxSize(),
                onZoomChanged = onZoomChanged,
                onBackgroundTap = onBackgroundTap
            )

        } else {

            when (loadState) {

                ViewerLoadState.Loading -> {

                    MicaLoadingIndicator(
                        diameter = 44.dp,
                        color = viewerGold
                    )
                }

                ViewerLoadState.Failed -> {

                    Column(
                        modifier = Modifier
                            .padding(24.dp),
                        horizontalAlignment =
                            Alignment.CenterHorizontally,
                        verticalArrangement =
                            Arrangement.spacedBy(16.dp)
                    ) {

                        BasicText(
                            text =
                                "Не удалось загрузить фото",
                            style = TextStyle(
                                color = viewerMuted,
                                fontSize = 15.sp
                            )
                        )

                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    Color(0xFF26221D)
                                )
                                .clickable(
                                    role = Role.Button
                                ) {
                                    retryVersion++
                                }
                                .padding(
                                    horizontal = 22.dp,
                                    vertical = 12.dp
                                )
                        ) {

                            BasicText(
                                text = "Повторить",
                                style = TextStyle(
                                    color = viewerGold,
                                    fontSize = 14.sp
                                )
                            )
                        }
                    }
                }

                ViewerLoadState.Ready -> Unit
            }
        }
    }
}

@Composable
internal fun ViewerCloseButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {

    Box(
        modifier = modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(
                Color.Black.copy(alpha = 0.38f)
            )
            .semantics {
                contentDescription = "Закрыть фото"
            }
            .clickable(
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {

        Canvas(
            modifier = Modifier.size(20.dp)
        ) {

            val inset = size.width * 0.2f

            val stroke = 1.8.dp.toPx()

            drawLine(
                color = viewerGold,
                start = Offset(
                    inset,
                    inset
                ),
                end = Offset(
                    size.width - inset,
                    size.height - inset
                ),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )

            drawLine(
                color = viewerGold,
                start = Offset(
                    size.width - inset,
                    inset
                ),
                end = Offset(
                    inset,
                    size.height - inset
                ),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }
    }
}