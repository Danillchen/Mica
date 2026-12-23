package mica.android

import android.content.Context
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.*
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import mica.network.ChatAttachment
import java.util.Locale

@Composable
internal fun rememberChatPlayer(chat: Chat, catalog: MessageCatalog, enabled: Boolean): ConversationPlayer {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val player = remember(chat.id, catalog) { ConversationPlayer(context, scope, chat, catalog) }
    DisposableEffect(player, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player.stop()
        }
        owner.lifecycle.addObserver(observer)
        val receiver = player.guard()
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        val stopObservingRoute = player.observePendingRouteLoss()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
            stopObservingRoute()
            player.stop()
        }
    }
    LaunchedEffect(enabled) { if (!enabled) player.stop() }
    return player
}

internal fun mediaTime(millis: Int): String {
    val seconds = millis.coerceAtLeast(0) / 1000
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

@Composable
private fun PlayControl(
    player: ConversationPlayer, selected: Boolean, label: String, interactive: Boolean = true, click: () -> Unit
) {
    val waiting = selected && player.loading
    val playing = selected && player.playing
    val surface = Modifier.background(Palette.panel, Metrics.pill)
    val symbol: @Composable BoxScope.() -> Unit = {
        if (waiting) LineIcon(Symbol.Close, 18.dp)
        else Canvas(Modifier.size(18.dp)) {
            val w = size.width
            if (playing) {
                for (x in listOf(.32f, .68f)) drawLine(Palette.ink, Offset(w*x, .16f*w),
                    Offset(w*x, .84f*w), w*.16f, StrokeCap.Round)
            } else {
                val path = Path().apply {
                    moveTo(.24f*w, .08f*w); lineTo(.92f*w, .5f*w); lineTo(.24f*w, .92f*w); close()
                }
                drawPath(path, Palette.ink)
            }
        }
    }
    if (interactive) {
        Control(when {
            waiting -> "Отменить загрузку"
            playing -> "Пауза"
            else -> label
        }, click, surface, shape = Metrics.pill, content = symbol)
    } else {
        // Leave the playback indicator visible but give the whole tile's tap to the message row.
        Box(surface.defaultMinSize(Metrics.touch, Metrics.touch), contentAlignment = Alignment.Center, content = symbol)
    }
}

/** Reduce the server envelope to level bars, preserving peaks in short syllables. */
internal fun voiceLevels(wave: ByteArray, count: Int): FloatArray {
    if (wave.isEmpty() || count <= 0) return FloatArray(0)
    val bars = FloatArray(count.coerceAtMost(128))
    for (i in bars.indices) {
        val from = i * wave.size / bars.size
        val end = maxOf(from + 1, (i + 1) * wave.size / bars.size)
        var peak = 0
        for (j in from until end) peak = maxOf(peak, wave[j].toInt() and 255)
        bars[i] = (peak.coerceAtMost(127) / 127f).coerceAtLeast(.12f)
    }
    return bars
}

@Composable
private fun SeekBar(
    player: ConversationPlayer, active: Boolean, modifier: Modifier, wave: ByteArray? = null, interactive: Boolean = true
) {
    val enabled = interactive && active && !player.loading && player.error == null
    val ratio = if (!active) 0f else if (player.loading) player.percent.coerceAtLeast(0) / 100f
        else player.position.toFloat() / player.duration.coerceAtLeast(1)
    var dragging by remember(player, enabled) { mutableStateOf<Float?>(null) }
    val shown = dragging ?: ratio
    val input = if (!enabled) Modifier else Modifier.pointerInput(player) {
        detectTapGestures { player.seek(it.x / size.width) }
    }.pointerInput(player) {
        detectHorizontalDragGestures(
            onDragEnd = { dragging?.let(player::seek); dragging = null },
            onDragCancel = { dragging = null }
        ) { change, _ ->
            change.consume()
            dragging = (change.position.x / size.width).coerceIn(0f, 1f)
        }
    }.semantics {
        contentDescription = "Перемотка"
        progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
        setProgress { player.seek(it); true }
    }
    val levels = remember(wave) { wave?.let { voiceLevels(it, 40) } }
    Canvas(modifier.height(32.dp).then(input)) {
        val cut = size.width * shown
        if (levels != null && levels.isNotEmpty()) {
            val step = size.width / levels.size
            levels.forEachIndexed { i, level ->
                val x = step * (i + .5f)
                val h = level * size.height * .34f
                drawLine(if (x <= cut) Palette.ink else Palette.muted, Offset(x, center.y - h),
                    Offset(x, center.y + h), step * .55f, StrokeCap.Round)
            }
        } else {
            drawLine(Palette.disabled, Offset(0f, center.y), Offset(size.width, center.y), 3.dp.toPx(), StrokeCap.Round)
            if (shown > 0) drawLine(Palette.ink, Offset(0f, center.y), Offset(cut, center.y), 3.dp.toPx(), StrokeCap.Round)
            if (enabled) drawCircle(Palette.ink, 4.dp.toPx(), Offset(cut, center.y))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MediaTile(item: ChatAttachment, id: String, player: ConversationPlayer, enabled: Boolean, onMenu: (() -> Unit)?) {
    val active = player.key == item.mediaKey(id)
    val action = { if (enabled) player.open(id, item) }
    if (item is ChatAttachment.Video) {
        val thumb = item.thumbnail
        var picture by remember(thumb) { mutableStateOf(thumb?.let(AttachmentImageLoader::cached)) }
        if (thumb != null && picture == null) LaunchedEffect(thumb) { picture = AttachmentImageLoader.load(thumb) }
        val tap = if (enabled) Modifier.semantics { contentDescription = "Воспроизвести видео" }
            .combinedClickable(role = androidx.compose.ui.semantics.Role.Button, onClick = action,
                onLongClickLabel = "Действия с сообщением", onLongClick = onMenu) else Modifier
        Box(Modifier.fillMaxWidth().aspectRatio(videoAspect(item).coerceIn(.9f, 2.2f))
            .clip(Metrics.compact).background(Palette.canvas).then(tap),
            contentAlignment = Alignment.Center) {
            picture?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            PlayControl(player, false, "Воспроизвести видео", interactive = false, click = action)
            BasicText(mediaTime(item.durationMs()), Modifier.align(Alignment.BottomStart).padding(6.dp)
                .background(Palette.scrim, Metrics.compact).padding(horizontal = 6.dp, vertical = 2.dp),
                style = Type.metadata.copy(color = Palette.ink))
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Metrics.inset)) {
            PlayControl(player, active, "Воспроизвести голосовое", interactive = enabled, click = action)
            Column(Modifier.weight(1f)) {
                SeekBar(
                    player, active, Modifier.fillMaxWidth(), (item as? ChatAttachment.Audio)?.wave, interactive = enabled
                )
                val status = when {
                    !active -> mediaTime(item.durationMs())
                    player.error != null -> "Повторить"
                    player.loading -> if (player.percent < 0) "Загрузка…" else player.percent.toString() + "%"
                    else -> mediaTime(player.position) + " / " + mediaTime(player.duration)
                }
                BasicText(status, Modifier.padding(end = 54.dp), maxLines = 1,
                    style = Type.metadata.copy(color = if (active && player.error != null) Palette.danger else Palette.ink))
            }
        }
    }
}

private fun videoAspect(item: ChatAttachment.Video): Float =
    if (item.width != null && item.height != null) item.width.toFloat() / item.height else 16f / 9

@Composable
internal fun VideoOverlay(player: ConversationPlayer) {
    val video = player.video ?: return
    Dialog(onDismissRequest = player::stop,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val motion = rememberMediaDismissMotion(player.key to video.id)
        Column(Modifier.fillMaxSize().then(motion.backdrop()).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().then(motion.chrome()), verticalAlignment = Alignment.CenterVertically) {
                IconControl(Symbol.Back, "Закрыть видео", onClick = player::stop)
                BasicText("Видео", style = Type.title)
            }
            // Gestures outside the picture area belong to the header and the seek/play row.
            Box(Modifier.weight(1f).fillMaxWidth().mediaSwipeToDismiss(motion, onDismiss = player::stop)) {
                Box(Modifier.fillMaxSize().then(motion.content()), contentAlignment = Alignment.Center) {
                    val error = player.error
                    when {
                        error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            BasicText(error, style = Type.secondary)
                            MessageActionText("Повторить", player::toggle)
                        }
                        player.loading -> BasicText(
                            if (player.percent < 0) "Загрузка видео…" else "Загрузка видео  ${player.percent}%",
                            style = Type.label
                        )
                        else -> AndroidView(
                            factory = { ctx -> PlaybackTexture(ctx, player) },
                            onRelease = { it.detachVideo() },
                            update = { it.keepScreenOn = player.playing },
                            modifier = Modifier.aspectRatio(videoAspect(video))
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth().then(motion.chrome()).padding(Metrics.inset),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.inset)) {
                PlayControl(player, true, "Воспроизвести видео") {
                    if (player.loading) player.stop() else player.toggle()
                }
                BasicText(mediaTime(player.position), style = Type.metadata)
                SeekBar(player, true, Modifier.weight(1f))
                BasicText(mediaTime(player.duration), style = Type.metadata)
            }
        }
    }
}

// TextureView follows the same Compose transform and alpha as the photo; a separate SurfaceView
// layer can otherwise leave a stationary or black rectangle behind during the drag.
private class PlaybackTexture(context: Context, private val player: ConversationPlayer) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private var output: Surface? = null

    init { surfaceTextureListener = this }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        detachVideo()
        output = Surface(texture).also(player::bind)
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        detachVideo()
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    fun detachVideo() {
        val surface = output ?: return
        output = null
        player.unbind(surface)
        surface.release()
    }
}
