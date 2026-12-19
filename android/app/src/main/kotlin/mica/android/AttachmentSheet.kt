package mica.android

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal class AttachmentSheetUiState {
    var expanded by mutableStateOf(false)
    var tab by mutableStateOf(OutgoingAttachmentType.Photo)
    var finishing by mutableStateOf(false)
    val session = AttachmentSheetSession()
    // Partial-access choices live only in the current composition.
    var fullAccessPhotos by mutableStateOf(emptyList<Uri>())
}

internal class AttachmentGalleryViewModel : ViewModel() {
    private var opening by mutableStateOf<AttachmentSheetOpening<AttachmentSheetUiState>?>(null)
    val replacement = AttachmentReplacement<Uri>()

    fun stateFor(chatId: String): AttachmentSheetUiState? = opening?.forChat(chatId)

    fun open(chatId: String) {
        if (stateFor(chatId) == null) opening = AttachmentSheetOpening(chatId, AttachmentSheetUiState())
    }

    fun close(chatId: String) {
        if (stateFor(chatId) != null) opening = null
    }

    fun keepOnly(chatId: String?) {
        if (opening?.forChat(chatId) == null) opening = null
    }

    fun clearPhotosWithoutFullAccess(access: GalleryAccess) {
        if (access != GalleryAccess.Full) opening?.let { stateFor(it.chatId)?.fullAccessPhotos = emptyList() }
    }
}

@Composable
internal fun AttachmentSheet(
    opened: AttachmentSheetUiState?,
    access: GalleryAccess,
    accessRevision: Int,
    existing: List<OutgoingAttachment>,
    onDismiss: () -> Unit,
    onPermission: () -> Unit,
    onSystemPicker: (OutgoingAttachmentType) -> Unit,
    onPhotos: (List<Uri>) -> Unit
) {
    val visible = opened != null
    // Retain a closed opening here only to render the existing exit animation.
    var leaving by remember { mutableStateOf<AttachmentSheetUiState?>(null) }
    if (opened != null) SideEffect { leaving = opened }
    val panel = opened ?: leaving
    val enabled = visible && panel?.finishing == false

    fun finish(action: () -> Unit) {
        val current = panel ?: return
        current.session.finish(visible) {
            current.finishing = true
            current.fullAccessPhotos = emptyList()
            action()
        }
    }

    BackHandler(enabled = visible) { finish(onDismiss) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compactHeight = maxHeight * 0.63f
        val expandedHeight = maxHeight * 0.94f
        AnimatedVisibility(visible, enter = fadeIn(tween(Motion.screen)), exit = fadeOut(tween(Motion.screen))) {
            Box(
                Modifier.fillMaxSize().background(Palette.scrim)
                    .semantics { contentDescription = "Закрыть панель вложений" }
                    .clickable(enabled = enabled, role = Role.Button) { finish(onDismiss) }
            )
        }

        AnimatedVisibility(
            visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(Motion.screen)) { it },
            exit = slideOutVertically(tween(Motion.screen)) { it }
        ) {
            val current = panel ?: return@AnimatedVisibility
            val height by animateDpAsState(
                if (current.expanded) expandedHeight else compactHeight, tween(Motion.screen), label = "attachmentSheetHeight"
            )
            val shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)
            val context = LocalContext.current
            val currentDismiss by rememberUpdatedState({ finish(onDismiss) })
            val photoType = OutgoingAttachmentType.Photo
            val replacing = requiresAttachmentReplacement(existing.map { it.type }, photoType)
            val available = attachmentSlots(existing.size, replacing)
            val attachedUris = remember(existing) {
                existing.filter { it.type == photoType }.map { it.uri }.toSet()
            }
            // Partial access can change its permitted files without changing the displayed access level.
            var partialChoices by remember(current, access, accessRevision) {
                mutableStateOf(emptyList<Uri>())
            }
            val chosen = when (access) {
                GalleryAccess.Full -> current.fullAccessPhotos
                GalleryAccess.Partial -> partialChoices
                GalleryAccess.Denied -> emptyList()
            }
            fun choose(photos: List<Uri>) {
                when (access) {
                    GalleryAccess.Full -> current.fullAccessPhotos = photos
                    GalleryAccess.Partial -> partialChoices = photos
                    GalleryAccess.Denied -> Unit
                }
            }
            val selected = remember(chosen, attachedUris, available) {
                keepEligiblePhotos(chosen, attachedUris, available)
            }
            SideEffect { if (chosen != selected) choose(selected) }
            // Keep grid pages, cache and scroll position across Gallery/File tab changes, not across openings.
            val gallery = key(current, access, accessRevision) {
                val list = rememberLazyGridState()
                remember(list) { LocalPhotoGridState(list) }
            }
            fun showSystemPicker(type: OutgoingAttachmentType) = finish { onSystemPicker(type) }

            Column(
                Modifier.fillMaxWidth().height(height).clip(shape).background(Palette.panel)
                    .border(Metrics.hairline, Palette.line, shape)
                    .pointerInput(Unit) { detectTapGestures {} }
                    .semantics { paneTitle = "Вложения" }
                    .navigationBarsPadding()
            ) {
                Box(
                    Modifier.fillMaxWidth().height(44.dp)
                        .pointerInput(current, enabled) {
                            if (enabled) {
                                var drag = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { drag = 0f },
                                    onDragEnd = {
                                        val threshold = 35.dp.toPx()
                                        if (drag < -threshold) current.expanded = true
                                        if (drag > threshold) {
                                            if (current.expanded) current.expanded = false else currentDismiss()
                                        }
                                    }
                                ) { change, amount ->
                                    change.consume()
                                    drag += amount
                                }
                            }
                        }
                        .semantics {
                            contentDescription = if (current.expanded) "Свернуть панель" else "Развернуть панель"
                        }
                        .clickable(role = Role.Button, enabled = enabled) { current.expanded = !current.expanded },
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(34.dp, 4.dp).clip(Metrics.shape).background(Palette.muted.copy(alpha = 0.55f)))
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SheetTab("Галерея", current.tab == photoType, enabled) { current.tab = photoType }
                    SheetTab("Видео", selected = null, enabled = enabled) { showSystemPicker(OutgoingAttachmentType.Video) }
                    SheetTab("Файлы", current.tab == OutgoingAttachmentType.File, enabled) {
                        current.tab = OutgoingAttachmentType.File
                    }
                }

                if (current.tab == photoType) {
                    Column(Modifier.weight(1f)) {
                        if (access == GalleryAccess.Denied) {
                            Column(
                                Modifier.fillMaxSize().padding(horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                SheetNote("Разрешите доступ, чтобы видеть фотографии здесь.")
                                Spacer(Modifier.height(14.dp))
                                SheetAction("Разрешить доступ", enabled = enabled, onClick = onPermission)
                                SheetAction("Системный выбор фото", enabled = enabled) { showSystemPicker(photoType) }
                            }
                        } else {
                            if (access == GalleryAccess.Partial) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    BasicText("Ограниченный доступ", Modifier.weight(1f),
                                        style = uiStyle(color = Palette.muted, fontSize = 13.sp))
                                    SheetAction("Изменить доступ", enabled = enabled, onClick = onPermission)
                                }
                            }
                            LocalPhotoGrid(
                                gallery = gallery,
                                selected = selected,
                                attached = attachedUris,
                                enabled = enabled,
                                onToggle = { uri ->
                                    if (enabled && uri !in attachedUris) {
                                        val currentChoices = if (access == GalleryAccess.Full) current.fullAccessPhotos else partialChoices
                                        val eligible = keepEligiblePhotos(currentChoices, attachedUris, available)
                                        val next = toggleAttachmentSelection(eligible, uri, available)
                                        if (next === eligible) {
                                            Toast.makeText(context, "Максимум 10 вложений", Toast.LENGTH_SHORT).show()
                                        }
                                        choose(next)
                                    }
                                },
                                onSystemPicker = { showSystemPicker(photoType) }
                            )
                        }
                    }
                    if (selected.isNotEmpty() && access != GalleryAccess.Denied) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.End) {
                            SheetAction("Добавить · ${selected.size}", emphasized = true, enabled = enabled) {
                                val currentChoices = if (access == GalleryAccess.Full) current.fullAccessPhotos else partialChoices
                                val batch = keepEligiblePhotos(currentChoices, attachedUris, available)
                                if (batch.isNotEmpty()) finish { onPhotos(batch) }
                            }
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 3.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().clip(Metrics.shape)
                                .background(Palette.panel)
                                .clickable(enabled = enabled, role = Role.Button) { showSystemPicker(OutgoingAttachmentType.File) }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LineIcon(Symbol.Folder)
                            Spacer(Modifier.width(10.dp))
                            BasicText("Выбрать файл", style = uiStyle(color = Palette.ink, fontSize = 15.sp))
                        }
                        BasicText("Недавние документы и выбор нескольких файлов доступны в системном окне.",
                            style = uiStyle(color = Palette.muted, fontSize = 13.sp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetTab(title: String, selected: Boolean?, enabled: Boolean, onClick: () -> Unit) {
    val action = if (selected == null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    else Modifier.selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
    BasicText(
        title,
        Modifier.clip(Metrics.shape).background(if (selected == true) Palette.hover else Palette.control)
            .then(action).padding(horizontal = 15.dp, vertical = 8.dp),
        style = uiStyle(color = if (selected == true) Palette.ink else Palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    )
}

@Composable
private fun SheetAction(title: String, emphasized: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    BasicText(
        title,
        Modifier.clip(Metrics.shape).background(if (emphasized) Palette.hover else Color.Transparent)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        style = uiStyle(color = Palette.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    )
}

@Composable
private fun SheetNote(text: String) {
    BasicText(text, style = uiStyle(color = Palette.muted, fontSize = 14.sp, textAlign = TextAlign.Center))
}

private class LocalPhotoGridState(val layout: LazyGridState) {
    val thumbnails = GalleryThumbnailLoader()
    var photos by mutableStateOf(emptyList<GalleryPhoto>())
    var finished by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
    var retryRequested = false
}

@Composable
private fun LocalPhotoGrid(
    gallery: LocalPhotoGridState,
    selected: List<Uri>,
    attached: Set<Uri>,
    enabled: Boolean,
    onToggle: (Uri) -> Unit,
    onSystemPicker: () -> Unit
) {
    val context = LocalContext.current
    LaunchedEffect(gallery, gallery.retry, enabled) {
        if (!enabled || gallery.failed) return@LaunchedEffect
        try {
            while (!gallery.finished) {
                if (gallery.photos.isNotEmpty() && !gallery.retryRequested) {
                    val boundary = gallery.photos.size - 18
                    snapshotFlow { gallery.layout.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                        .first { it >= boundary }
                }
                val next = LocalGalleryRepository.page(context, gallery.photos.lastOrNull())
                gallery.photos = gallery.photos + next
                gallery.finished = next.size < LocalGalleryRepository.PAGE_SIZE
                gallery.retryRequested = false
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            gallery.failed = true
        }
    }

    fun retry() {
        gallery.failed = false
        gallery.retryRequested = true
        gallery.retry++
    }

    if (gallery.photos.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            when {
                gallery.failed -> {
                    SheetNote("Не удалось открыть галерею.")
                    SheetAction("Повторить", enabled = enabled, onClick = ::retry)
                    SheetAction("Системный выбор фото", enabled = enabled, onClick = onSystemPicker)
                }
                gallery.finished -> {
                    SheetNote("Нет доступных фотографий.")
                    SheetAction("Системный выбор фото", enabled = enabled, onClick = onSystemPicker)
                }
                else -> MicaLoadingIndicator(diameter = 24.dp)
            }
        }
        return
    }

    Column {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = gallery.layout,
            modifier = Modifier.weight(1f),
            userScrollEnabled = enabled,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(gallery.photos, key = { it.id }) { photo ->
                val order = selected.indexOf(photo.uri) + 1
                GalleryTile(photo, order, photo.uri in attached, gallery.thumbnails, enabled, onToggle)
            }
        }
        if (gallery.failed) SheetAction("Повторить загрузку фотографий", enabled = enabled, onClick = ::retry)
    }
}

@Composable
private fun GalleryTile(
    photo: GalleryPhoto,
    order: Int,
    attached: Boolean,
    thumbnails: GalleryThumbnailLoader,
    enabled: Boolean,
    onToggle: (Uri) -> Unit
) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, photo.uri, thumbnails) {
        try {
            value = thumbnails.load(context, photo.uri)?.asImageBitmap()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            value = null
        }
    }
    Box(
        Modifier.aspectRatio(1f).background(Palette.control)
            .semantics {
                contentDescription = "Фотография"
                if (attached) stateDescription = "Уже прикреплена"
                else if (order > 0) stateDescription = "Выбрана под номером $order"
            }
            .selectable(selected = attached || order > 0, enabled = enabled && !attached, role = Role.Checkbox) {
                onToggle(photo.uri)
            }
    ) {
        image?.let {
            Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (order > 0 || attached) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(5.dp).size(24.dp).clip(Metrics.shape).background(Palette.ink),
                contentAlignment = Alignment.Center
            ) {
                BasicText(if (attached) "✓" else order.toString(),
                    style = uiStyle(color = Palette.panel, fontSize = 13.sp, fontWeight = FontWeight.Bold))
            }
        }
    }
}
