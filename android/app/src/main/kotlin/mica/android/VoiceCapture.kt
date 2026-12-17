package mica.android

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlinx.coroutines.delay

internal class VoiceCapture(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var started = 0L
    private val peaks = ArrayList<Int>()
    var recording by mutableStateOf(false)
        private set
    var time by mutableLongStateOf(0L)
        private set
    var level by mutableFloatStateOf(0f)
        private set

    private fun show(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    @Suppress("DEPRECATION")
    fun start() {
        if (recorder != null || Build.VERSION.SDK_INT < 29) return
        try {
            val output = VoiceDraft.newFile(context)
            file = output
            val mic = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            recorder = mic
            mic.setAudioSource(MediaRecorder.AudioSource.MIC)
            mic.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            mic.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            mic.setAudioChannels(1)
            mic.setAudioSamplingRate(48000)
            mic.setAudioEncodingBitRate(32000)
            mic.setMaxDuration(VoiceDraft.MAX_MS.toInt() + 1000)
            mic.setOutputFile(output.absolutePath)
            mic.setOnErrorListener { item, _, _ ->
                if (recorder === item) { cancel(); show("Запись прервалась") }
            }
            mic.prepare()
            mic.start()
            peaks.clear()
            started = SystemClock.elapsedRealtime()
            time = 0
            level = 0f
            recording = true
        } catch (_: Exception) {
            cancel()
            show("Микрофон или запись Opus недоступны")
        }
    }

    fun sample() {
        val mic = recorder ?: return
        val peak = runCatching { mic.maxAmplitude }.getOrDefault(0)
        peaks.add(peak)
        level = kotlin.math.sqrt(peak.coerceIn(0,32767) / 32767f)
        time = SystemClock.elapsedRealtime() - started
    }

    fun stop(save: (VoiceDraft) -> Boolean) {
        val mic = recorder ?: return
        val output = file ?: return
        sample()
        recorder = null
        recording = false
        val good = runCatching { mic.stop() }.isSuccess
        runCatching { mic.release() }
        val saved = good && time >= 700 && output.length() > 0 && runCatching {
            save(VoiceDraft(output, minOf(time, VoiceDraft.MAX_MS), VoiceDraft.envelope(peaks)))
        }.getOrDefault(false)
        if (!saved) {
            output.delete()
            show(if (time < 700) "Слишком короткая запись" else "Не удалось подготовить запись")
        }
        file = null
        peaks.clear()
    }

    fun cancel() {
        val mic = recorder
        recorder = null
        recording = false
        if (mic != null) {
            runCatching { mic.stop() }
            runCatching { mic.release() }
        }
        file?.delete()
        file = null
        peaks.clear()
    }
}

@Composable
internal fun rememberVoiceRecorder(
    chatId: String, enabled: Boolean, stage: (VoiceDraft) -> Boolean, beforeStart: () -> Unit
): Pair<VoiceCapture, () -> Unit> {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val recorder = remember(chatId) { VoiceCapture(context) }
    val ready by rememberUpdatedState(enabled)
    val save by rememberUpdatedState(stage)
    val before by rememberUpdatedState(beforeStart)
    var pending by remember { mutableStateOf<String?>(null) }

    fun start() {
        if (ready && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            before()
            recorder.start()
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (pending == chatId && granted) start()
        else if (!granted) Toast.makeText(context, "Для голосовых нужен доступ к микрофону", Toast.LENGTH_SHORT).show()
        pending = null
    }
    DisposableEffect(owner, recorder) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { pending = null; recorder.cancel() }
        }
        owner.lifecycle.addObserver(listener)
        onDispose { owner.lifecycle.removeObserver(listener); recorder.cancel() }
    }
    LaunchedEffect(enabled, recorder.recording) {
        if (!enabled) recorder.cancel()
        while (recorder.recording) {
            recorder.sample()
            if (recorder.time >= VoiceDraft.MAX_MS) recorder.stop(save)
            delay(80)
        }
    }
    return recorder to {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else if (pending == null) {
            pending = chatId
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
