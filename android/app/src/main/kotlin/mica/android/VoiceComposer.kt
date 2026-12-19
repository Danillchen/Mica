package mica.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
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
    val context = LocalContext.current.applicationContext
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    val routeObserver = remember(audio) { audio?.let { MediaRouteObserver(it, draftAudioAttributes) } }
    var state by remember(clip) { mutableStateOf(VoicePreviewPlayback.State()) }
    val playback = remember(clip, audio, routeObserver) {
        VoicePreviewPlayback(
            open = { DraftMediaPlayer(clip.file.absolutePath) },
            requestAudioFocus = { onLost -> audio?.let { requestDraftAudioFocus(it, onLost) } },
            privateOutputIds = { routeObserver?.privateOutputIds().orEmpty() }
        ) { state = it }
    }
    val phase = state.phase
    val playing = phase == VoicePreviewPlayback.Phase.Playing
    val preparing = phase == VoicePreviewPlayback.Phase.Preparing
    val failed = phase == VoicePreviewPlayback.Phase.Failed
    val canSeek = !busy && clip.duration > 0 && (playing || phase == VoicePreviewPlayback.Phase.Paused)
    val levels = remember(clip) { voiceLevels(clip.wave,36) }
    val acceptsRouteLoss by rememberUpdatedState(!busy)

    SideEffect { playback.setBlocked(busy) }
    DisposableEffect(playback, owner, context, routeObserver) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) playback.close()
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && acceptsRouteLoss &&
                    owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) playback.onOutputBecomingNoisy()
            }
        }
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        val unregisterRouteObserver = routeObserver?.observeRemovals { removed ->
            if (acceptsRouteLoss && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                playback.onPrivateOutputsRemoved(removed)
            }
        }
        owner.lifecycle.addObserver(listener)
        onDispose {
            owner.lifecycle.removeObserver(listener)
            unregisterRouteObserver?.invoke()
            context.unregisterReceiver(receiver)
            playback.close()
        }
    }
    LaunchedEffect(playback, playing, busy) {
        if (playing && !busy) {
            while (true) {
                playback.poll()
                delay(150)
            }
        }
    }
    Row(Modifier.fillMaxWidth().background(Palette.panel).padding(5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        IconControl(Symbol.Close, "Удалить запись", enabled = !busy) { playback.close(); remove() }
        Control(
            if (preparing) "Подготовка записи" else if (playing) "Пауза" else "Прослушать запись",
            playback::toggle, enabled = !busy && !preparing, shape = Metrics.pill
        ) {
            BasicText(if (preparing) "…" else if (playing) "Ⅱ" else "▶", style = Type.body)
        }
        Canvas(Modifier.weight(1f).height(48.dp).semantics {
            if (canSeek) {
                val ratio = (state.position.toDouble() / clip.duration).toFloat().coerceIn(0f, 1f)
                contentDescription = "Позиция в голосовом сообщении"
                stateDescription = "${mediaTime(state.position)} из ${mediaTime(clip.duration.toInt())}"
                progressBarRangeInfo = ProgressBarRangeInfo(ratio, 0f..1f)
                setProgress { value ->
                    value.isFinite() && playback.seekTo((clip.duration * value.coerceIn(0f, 1f)).toInt())
                }
            }
        }.pointerInput(playback, canSeek) {
            if (canSeek) detectTapGestures { p ->
                if (size.width > 0) {
                    val fraction = (p.x / size.width).coerceIn(0f, 1f)
                    playback.seekTo((clip.duration * fraction).toInt())
                }
            }
        }) {
            val step = size.width / levels.size
            levels.forEachIndexed { i, height ->
                val x = (i+.5f)*step
                val h = height * size.height * .32f
                drawLine(if (i*clip.duration < state.position.toLong()*levels.size) Palette.ink else Palette.muted,
                    Offset(x,center.y-h), Offset(x,center.y+h),step*.55f,StrokeCap.Round)
            }
        }
        BasicText(
            when {
                failed -> "Ошибка"
                state.audioUnavailable -> "Звук недоступен"
                canSeek -> "${mediaTime(state.position)} / ${mediaTime(clip.duration.toInt())}"
                else -> mediaTime(clip.duration.toInt())
            },
            style = Type.metadata
        )
        IconControl(Symbol.Send,"Отправить голосовое",enabled = canSend && !busy) { playback.close(); send() }
    }
}


private val draftAudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

private fun requestDraftAudioFocus(audio: AudioManager, onLost: () -> Unit): (() -> Unit)? {
    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(draftAudioAttributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change -> if (change < 0) onLost() }, Handler(Looper.getMainLooper()))
        .build()
    if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null
    return { audio.abandonAudioFocusRequest(request) }
}

private class DraftMediaPlayer(private val path: String) : VoicePreviewPlayback.Player {
    private val player = MediaPlayer()

    override fun prepare(ready: () -> Unit, complete: () -> Unit, error: () -> Unit, seekComplete: () -> Unit) {
        player.setAudioAttributes(draftAudioAttributes)
        player.setDataSource(path)
        player.setOnPreparedListener { ready() }
        player.setOnCompletionListener { complete() }
        player.setOnErrorListener { _, _, _ -> error(); true }
        player.setOnSeekCompleteListener { seekComplete() }
        player.prepareAsync()
    }

    override fun play() = player.start()
    override fun pause() = player.pause()
    override fun seekTo(ms: Int) = player.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST)
    override fun position(): Int = player.currentPosition
    override fun release() = player.release()
}
