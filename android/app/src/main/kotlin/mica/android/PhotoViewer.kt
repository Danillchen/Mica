package mica.android

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import mica.network.ChatAttachment



private enum class ViewerLoadState {
    Loading,
    Ready,
    Failed
}

@Composable
internal fun PhotoViewer(
    photos: List<ChatAttachment.Photo>,
    initialIndex: Int = 0,
    album: PhotoAlbumIdentity? = null,
    opening: Long = 0,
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
    val gestureAlbum = remember(photos) { photos.map { it.id } }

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
                .background(Palette.canvas)
                .mediaSwipeToDismiss(
                    enabled = zoomedPages[pagerState.currentPage] != true && !pagerState.isScrollInProgress,
                    gestureKey = gestureAlbum to pagerState.currentPage,
                    onDismiss = onDismiss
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

                val zoomIdentity = remember(album, opening, page) {
                    album?.saveOpenPhoto(page)?.takeIf { it.isNotEmpty() }?.let {
                        listOf("photo-zoom-v1", opening.toString()) + it
                    }
                }
                ViewerImage(
                    photo = photos[page],
                    modifier = Modifier.fillMaxSize(),
                    zoomIdentity = zoomIdentity,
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
                            .clip(Metrics.shape)
                            .background(
                                Palette.scrim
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
                            style = uiStyle(
                                color = Palette.ink,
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
    zoomIdentity: List<String>? = null,
    onZoomChanged: (Boolean) -> Unit = {},
    onBackgroundTap: () -> Unit = {}
) {

    val zoomState = key(photo.id, zoomIdentity) {
        if (zoomIdentity == null) remember { mutableStateOf(PhotoZoomAnchor.Fit) }
        else {
            val saver = remember(zoomIdentity) {
                listSaver<PhotoZoomAnchor, String>(
                    save = { it.saveForPage(zoomIdentity) }, restore = { PhotoZoomAnchor.restoreForPage(zoomIdentity, it) }
                )
            }
            rememberSaveable(stateSaver = saver) { mutableStateOf(PhotoZoomAnchor.Fit) }
        }
    }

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
                AttachmentImageLoader.load(
                    url,
                    retainOriginal = url == photo.baseUrl && url != photo.previewUrl
                )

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
                zoomState = zoomState,
                modifier = Modifier.fillMaxSize(),
                onZoomChanged = onZoomChanged,
                onBackgroundTap = onBackgroundTap
            )

        } else {

            when (loadState) {

                ViewerLoadState.Loading -> {

                    MicaLoadingIndicator(
                        diameter = 44.dp,
                        color = Palette.ink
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
                            style = uiStyle(
                                color = Palette.muted,
                                fontSize = 15.sp
                            )
                        )

                        Box(
                            modifier = Modifier
                                .clip(Metrics.shape)
                                .background(
                                    Palette.control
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
                                style = uiStyle(
                                    color = Palette.ink,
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
            .clip(Metrics.shape)
            .background(
                Palette.scrim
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
                color = Palette.ink,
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
                color = Palette.ink,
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
