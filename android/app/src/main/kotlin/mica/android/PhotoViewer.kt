package mica.android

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
    saving: Boolean = false,
    onSave: ((ChatAttachment.Photo) -> Unit)? = null,
    onCancelSave: () -> Unit = {},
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

        val motion = rememberMediaDismissMotion(gestureAlbum to pagerState.currentPage)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(motion.backdrop())
                .mediaSwipeToDismiss(
                    enabled = zoomedPages[pagerState.currentPage] != true && !pagerState.isScrollInProgress,
                    motion = motion,
                    onDismiss = onDismiss
                )
        ) {

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(motion.content())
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
                    fullResolution = page == pagerState.currentPage,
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
                    .then(motion.chrome())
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

                val current = photos.getOrNull(pagerState.currentPage)
                if (saving) {
                    CancelPhotoSave(onCancelSave, Modifier.align(Alignment.CenterEnd))
                } else if (current?.exportUrl != null && onSave != null) {
                    IconControl(Symbol.Download, "Сохранить фото", Modifier.align(Alignment.CenterEnd)
                        .clip(Metrics.shape).background(Palette.scrim), enabled = !pagerState.isScrollInProgress) {
                        onSave(current)
                    }
                }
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
    fullResolution: Boolean = true,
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

    val sources = remember(photo.baseUrl, photo.previewUrl) {
        listOfNotNull(photo.baseUrl, photo.previewUrl).distinct()
    }
    var retryVersion by remember(photo.id, sources) { mutableIntStateOf(0) }
    var bitmap by remember(photo.id, sources) {
        // A visible thumbnail is available on the very first frame, before the network effect starts.
        mutableStateOf(sources.firstNotNullOfOrNull(AttachmentImageLoader::cached))
    }
    var loadState by remember(photo.id, sources) {
        mutableStateOf(if (bitmap != null) ViewerLoadState.Ready else ViewerLoadState.Loading)
    }

    LaunchedEffect(photo.id, sources, fullResolution, retryVersion) {
        // Adjacent pager pages may use a preview. They must not queue large originals ahead of a tapped photo.
        if (!fullResolution && bitmap != null) return@LaunchedEffect
        val candidates = if (fullResolution) sources else listOfNotNull(photo.previewUrl).filter { it != photo.baseUrl }
        if (!fullResolution && candidates.isEmpty()) return@LaunchedEffect
        if (bitmap == null) loadState = ViewerLoadState.Loading
        for (url in candidates) {
            val loaded = AttachmentImageLoader.load(
                url, retainOriginal = fullResolution && url == photo.baseUrl && url != photo.previewUrl
            )
            if (loaded != null) {
                bitmap = loaded
                loadState = ViewerLoadState.Ready
                return@LaunchedEffect
            }
        }
        loadState = if (bitmap != null) ViewerLoadState.Ready else ViewerLoadState.Failed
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
internal fun CancelPhotoSave(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Control("Отменить сохранение фото", onClick, modifier.clip(Metrics.pill).background(Palette.scrim),
        shape = Metrics.pill) {
        MicaLoadingIndicator(diameter = 28.dp, color = Palette.ink)
        LineIcon(Symbol.Close, 15.dp)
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
