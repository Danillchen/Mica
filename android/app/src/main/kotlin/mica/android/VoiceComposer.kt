package mica.android

import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay

@Composable
internal fun VoiceMic(click: () -> Unit) {
    Control("Записать голосовое", click, shape = Metrics.pill) {
        Canvas(Modifier.size(22.dp)) {
            val pen = 1.8.dp.toPx()
            val w = size.width
            drawRoundRect(Palette.ink, Offset(w*.34f,w*.05f), androidx.compose.ui.geometry.Size(w*.32f,w*.55f),
                androidx.compose.ui.geometry.CornerRadius(w*.16f), style = androidx.compose.ui.graphics.drawscope.Stroke(pen))
            drawArc(Palette.ink,0f,180f,false,Offset(w*.18f,w*.13f),
                androidx.compose.ui.geometry.Size(w*.64f,w*.64f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(pen,cap = StrokeCap.Round))
            drawLine(Palette.ink, Offset(w*.5f,w*.77f), Offset(w*.5f,w*.96f),pen, StrokeCap.Round)
        }
    }
}

@Composable
internal fun VoiceRecording(capture: VoiceCapture, save: (VoiceDraft) -> Boolean) {
    BackHandler { capture.cancel() }
    Row(Modifier.fillMaxWidth().background(Palette.panel).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        IconControl(Symbol.Close, "Отменить запись", onClick = capture::cancel)
        StatusDot(Palette.danger, 7.dp)
        BasicText(mediaTime(capture.time.toInt()), style = Type.label)
        BasicText("Запись", Modifier.weight(1f), style = Type.secondary)
        Canvas(Modifier.size(32.dp)) {
            for (i in -2..2) {
                val x = center.x + 5.dp.toPx()*i
                val h = 2.dp.toPx() + (1f - kotlin.math.abs(i) * .3f) * capture.level * 12.dp.toPx()
                drawLine(Palette.ink, Offset(x,center.y-h), Offset(x,center.y+h),2.dp.toPx(), StrokeCap.Round)
            }
        }
        Control("Завершить запись", { capture.stop(save) }, shape = Metrics.pill) {
            Box(Modifier.size(14.dp).background(Palette.ink,Metrics.shape))
        }
    }
}

@Composable
internal fun VoicePreview(clip: VoiceDraft, remove: () -> Unit, send: () -> Unit, canSend: Boolean, busy: Boolean) {
    val owner = LocalLifecycleOwner.current
    var player by remember(clip) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(clip) { mutableStateOf(false) }
    var position by remember(clip) { mutableIntStateOf(0) }
    var failed by remember(clip) { mutableStateOf(false) }
    val levels = remember(clip) { voiceLevels(clip.wave,36) }
    fun close() {
        val previous = player
        player = null
        playing = false
        position = 0
        previous?.release()
    }
    DisposableEffect(clip,owner) {
        val listener = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) close() }
        owner.lifecycle.addObserver(listener)
        onDispose { owner.lifecycle.removeObserver(listener); close() }
    }
    LaunchedEffect(playing,busy) {
        if (busy) close()
        while (playing) {
            position = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
            delay(150)
        }
    }
    fun toggle() {
        try {
            val current = player
            if (current == null) {
                failed = false
                val next = MediaPlayer()
                player = next
                next.setDataSource(clip.file.absolutePath)
                next.setOnCompletionListener { if (it === player) close() }
                next.setOnErrorListener { item,_,_ -> if(item === player) { close(); failed = true }; true }
                next.setOnPreparedListener { if (it === player) { it.start(); playing = true } }
                next.prepareAsync()
            } else if (playing) { current.pause(); playing = false }
            else { current.start(); playing = true }
        } catch (_: Exception) { close(); failed = true }
    }
    Row(Modifier.fillMaxWidth().background(Palette.panel).padding(5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IconControl(Symbol.Close, "Удалить запись", enabled = !busy) { close(); remove() }
        Control(if (playing) "Пауза" else "Прослушать запись", ::toggle, enabled = !busy, shape = Metrics.pill) {
            BasicText(if (playing) "Ⅱ" else "▶", style = Type.body)
        }
        Canvas(Modifier.weight(1f).height(38.dp).pointerInput(clip) {
            detectTapGestures { p ->
                val target = (clip.duration * p.x / size.width).toInt().coerceIn(0,clip.duration.toInt())
                if (player != null && runCatching { player?.seekTo(target) }.isSuccess) position = target
            }
        }) {
            val step = size.width / levels.size
            levels.forEachIndexed { i, height ->
                val x = (i+.5f)*step
                val h = height * size.height * .32f
                drawLine(if (i*clip.duration < position*levels.size) Palette.ink else Palette.muted,
                    Offset(x,center.y-h), Offset(x,center.y+h),step*.55f,StrokeCap.Round)
            }
        }
        BasicText(if (failed) "Ошибка" else mediaTime(if (position>0) position else clip.duration.toInt()),style = Type.metadata)
        IconControl(Symbol.Send,"Отправить голосовое",enabled = canSend && !busy) { close(); send() }
    }
}
