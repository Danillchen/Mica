package mica.android

import android.net.Uri
import android.widget.Toast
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
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

private val sheetSurface = Color(0xFF181818)
private val sheetGold = Color(0xFFF1C67B)
private val sheetInk = Color(0xFFF3EFEB)
private val sheetMuted = Color(0xFFC7BDB4)

@Composable
internal fun AttachmentSheet(
    visible: Boolean,
    access: GalleryAccess,
    accessRevision: Int,
    existing: List<OutgoingAttachment>,
    onDismiss: () -> Unit,
    onPermission: () -> Unit,
    onSystemPicker: (OutgoingAttachmentType) -> Unit,
    onPhotos: (List<Uri>) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compactHeight = maxHeight * 0.63f
        val expandedHeight = maxHeight * 0.94f
        AnimatedVisibility(visible, enter = fadeIn(tween(200)), exit = fadeOut(tween(180))) {
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.64f))
                    .semantics { contentDescription = "Закрыть панель вложений" }
                    .clickable(role = Role.Button, onClick = onDismiss)
            )
        }

        AnimatedVisibility(
            visible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(240)) { it },
            exit = slideOutVertically(tween(200)) { it }
        ) {
            var expanded by remember { mutableStateOf(false) }
            var tab by remember { mutableStateOf(OutgoingAttachmentType.Photo) }
            var selected by remember { mutableStateOf(emptyList<Uri>()) }
            LaunchedEffect(visible) {
                if (visible) {
                    expanded = false
                    tab = OutgoingAttachmentType.Photo
                    selected = emptyList()
                }
            }
            val height by animateDpAsState(
                if (expanded) expandedHeight else compactHeight, tween(220), label = "attachmentSheetHeight"
            )
            val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            val context = LocalContext.current
            val currentDismiss by rememberUpdatedState(onDismiss)
            val photoType = OutgoingAttachmentType.Photo
            val replacing = requiresAttachmentReplacement(existing.map { it.type }, photoType)
            val available = attachmentSlots(existing.size, replacing)
            val attachedUris = remember(existing) {
                existing.filter { it.type == photoType }.map { it.uri }.toSet()
            }

            Column(
                Modifier.fillMaxWidth().height(height).clip(shape).background(sheetSurface)
                    .border(1.dp, sheetGold.copy(alpha = 0.14f), shape)
                    .pointerInput(Unit) { detectTapGestures {} }
                    .semantics { paneTitle = "Вложения" }
                    .navigationBarsPadding()
            ) {
                Box(
                    Modifier.fillMaxWidth().height(31.dp)
                        .pointerInput(expanded) {
                            var drag = 0f
                            detectVerticalDragGestures(
                                onDragStart = { drag = 0f },
                                onDragEnd = {
                                    val threshold = 35.dp.toPx()
                                    if (drag < -threshold) expanded = true
                                    if (drag > threshold) {
                                        if (expanded) expanded = false else currentDismiss()
                                    }
                                }
                            ) { change, amount ->
                                change.consume()
                                drag += amount
                            }
                        }
                        .semantics {
                            contentDescription = if (expanded) "Свернуть панель" else "Развернуть панель"
                            onClick { expanded = !expanded; true }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(Modifier.size(34.dp, 4.dp).clip(CircleShape).background(sheetMuted.copy(alpha = 0.55f)))
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SheetTab("Галерея", tab == photoType) { tab = photoType }
                    SheetTab("Файлы", tab == OutgoingAttachmentType.File) { tab = OutgoingAttachmentType.File }
                }

                if (tab == photoType) {
                    Column(Modifier.weight(1f)) {
                        if (access == GalleryAccess.Denied) {
                            Column(
                                Modifier.fillMaxSize().padding(horizontal = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                SheetNote("Разрешите доступ, чтобы видеть фотографии здесь.")
                                Spacer(Modifier.height(14.dp))
                                SheetAction("Разрешить доступ", onClick = onPermission)
                                SheetAction("Системный выбор фото") { onSystemPicker(photoType) }
                            }
                        } else {
                            if (access == GalleryAccess.Partial) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    BasicText("Ограниченный доступ", Modifier.weight(1f),
                                        style = TextStyle(color = sheetMuted, fontSize = 13.sp))
                                    SheetAction("Изменить доступ", onClick = onPermission)
                                }
                            }
                            key(access, accessRevision) {
                                LocalPhotoGrid(
                                    selected = selected,
                                    attached = attachedUris,
                                    onToggle = { uri ->
                                        val next = toggleAttachmentSelection(selected, uri, available)
                                        if (next === selected) {
                                            Toast.makeText(context, "Максимум 10 вложений", Toast.LENGTH_SHORT).show()
                                        }
                                        selected = next
                                    },
                                    onSystemPicker = { onSystemPicker(photoType) }
                                )
                            }
                        }
                    }
                    if (selected.isNotEmpty() && access != GalleryAccess.Denied) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.End) {
                            SheetAction("Добавить · ${selected.size}", emphasized = true) {
                                onPhotos(selected)
                            }
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 3.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF24211E))
                                .clickable(role = Role.Button) { onSystemPicker(OutgoingAttachmentType.File) }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AttachmentTypeIcon(OutgoingAttachmentType.File)
                            Spacer(Modifier.width(10.dp))
                            BasicText("Выбрать файл", style = TextStyle(color = sheetInk, fontSize = 15.sp))
                        }
                        BasicText("Недавние документы и выбор нескольких файлов доступны в системном окне.",
                            style = TextStyle(color = sheetMuted, fontSize = 13.sp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetTab(title: String, selected: Boolean, onClick: () -> Unit) {
    BasicText(
        title,
        Modifier.clip(CircleShape).background(if (selected) Color(0xFF382E23) else Color(0xFF222222))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 8.dp),
        style = TextStyle(color = if (selected) sheetGold else sheetMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    )
}

@Composable
private fun SheetAction(title: String, emphasized: Boolean = false, onClick: () -> Unit) {
    BasicText(
        title,
        Modifier.clip(RoundedCornerShape(10.dp)).background(if (emphasized) sheetGold else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        style = TextStyle(color = if (emphasized) sheetSurface else sheetGold, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    )
}

@Composable
private fun SheetNote(text: String) {
    BasicText(text, style = TextStyle(color = sheetMuted, fontSize = 14.sp, textAlign = TextAlign.Center))
}

@Composable
private fun LocalPhotoGrid(
    selected: List<Uri>,
    attached: Set<Uri>,
    onToggle: (Uri) -> Unit,
    onSystemPicker: () -> Unit
) {
    val context = LocalContext.current
    val thumbnails = remember { GalleryThumbnailLoader() }
    val grid = rememberLazyGridState()
    var photos by remember { mutableStateOf(emptyList<GalleryPhoto>()) }
    var finished by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }

    LaunchedEffect(retry) {
        try {
            while (!finished) {
                val next = LocalGalleryRepository.page(context, photos.lastOrNull())
                photos = photos + next
                finished = next.size < LocalGalleryRepository.PAGE_SIZE
                if (!finished) {
                    val boundary = photos.size - 18
                    snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                        .first { it >= boundary }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        }
    }

    if (photos.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            when {
                failed -> {
                    SheetNote("Не удалось открыть галерею.")
                    SheetAction("Повторить") { failed = false; retry++ }
                    SheetAction("Системный выбор фото", onClick = onSystemPicker)
                }
                finished -> {
                    SheetNote("Нет доступных фотографий.")
                    SheetAction("Системный выбор фото", onClick = onSystemPicker)
                }
                else -> MicaLoadingIndicator(diameter = 24.dp)
            }
        }
        return
    }

    Column {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            state = grid,
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            items(photos, key = { it.id }) { photo ->
                val order = selected.indexOf(photo.uri) + 1
                GalleryTile(photo, order, photo.uri in attached, thumbnails, onToggle)
            }
        }
        if (failed) SheetAction("Повторить загрузку фотографий") { failed = false; retry++ }
    }
}

@Composable
private fun GalleryTile(
    photo: GalleryPhoto,
    order: Int,
    attached: Boolean,
    thumbnails: GalleryThumbnailLoader,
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
        Modifier.aspectRatio(1f).background(Color(0xFF252321))
            .semantics {
                contentDescription = "Фотография"
                if (attached) stateDescription = "Уже прикреплена"
                else if (order > 0) stateDescription = "Выбрана под номером $order"
            }
            .selectable(selected = attached || order > 0, enabled = !attached, role = Role.Checkbox) {
                onToggle(photo.uri)
            }
    ) {
        image?.let {
            Image(it, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (order > 0 || attached) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(5.dp).size(24.dp).clip(CircleShape).background(sheetGold),
                contentAlignment = Alignment.Center
            ) {
                BasicText(if (attached) "✓" else order.toString(),
                    style = TextStyle(color = sheetSurface, fontSize = 13.sp, fontWeight = FontWeight.Bold))
            }
        }
    }
}
