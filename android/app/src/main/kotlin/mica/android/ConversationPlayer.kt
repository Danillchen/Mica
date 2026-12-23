package mica.android

import android.content.*
import android.media.*
import android.view.Surface
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import mica.network.ChatAttachment

internal fun ChatAttachment.mediaKey(message: String): String = when (this) {
    is ChatAttachment.Audio -> "$message/a/$id"
    is ChatAttachment.Video -> "$message/v/$id"
    else -> error("Not playable")
}

internal fun ChatAttachment.durationMs(): Int = when (this) {
    is ChatAttachment.Audio -> duration
    is ChatAttachment.Video -> duration
    else -> null
}?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: 0

internal class ConversationPlayer(
    private val context: Context, private val scope: CoroutineScope,
    private val chat: Chat, private val catalog: MessageCatalog,
    private val createPlayer: () -> MediaPlayer = { MediaPlayer() },
    private val prepareSource: suspend (
        PlaybackSource, MediaPlayer, Boolean, suspend () -> String, (Int) -> Unit
    ) -> Unit = PlaybackSource::prepare
) {
    var key by mutableStateOf<String?>(null)
        private set
    var video by mutableStateOf<ChatAttachment.Video?>(null)
        private set
    var position by mutableIntStateOf(0)
        private set
    var duration by mutableIntStateOf(0)
        private set
    var loading by mutableStateOf(false)
        private set
    var percent by mutableIntStateOf(-1)
        private set
    var playing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var active: MediaPlayer? = null
    private var source: PlaybackSource? = null
    private var preparing: PlaybackSource? = null
    private var work: Job? = null
    private var tick: Job? = null
    @Volatile private var serial = 0
    private var surface: Surface? = null
    private var pendingStart: PendingMediaAutoplay? = null
    private var message = ""
    private var attachment: ChatAttachment? = null
    private val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val routes = MediaRouteObserver(audio, attributes)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener { change ->
            if (change < 0) pause()
        }.build()

    fun bind(output: Surface) {
        if (video == null) return
        surface = output
        val player = active ?: return
        try {
            player.setSurface(output)
            startPending()
        } catch (_: IllegalStateException) { failed() }
    }

    fun unbind(output: Surface) {
        if (surface !== output) return
        surface = null
        pause()
        runCatching { active?.setSurface(null) }
    }

    fun reconcile(messages: List<ConversationMessage>) {
        val current = key ?: return
        val row = messages.firstOrNull { it.id == message && !it.removed }
        if (row == null || row.attachments.none {
            (it is ChatAttachment.Video || it is ChatAttachment.Audio) && it.mediaKey(message) == current
        }) stop()
    }

    private fun release(player: MediaPlayer?, media: PlaybackSource?) {
        media?.cancel()
        if (player == null && media == null) return
        // MediaPlayer.release may wait for an extractor read. Never block navigation on it.
        Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
            try { player?.release() } finally { media?.close() }
        })
    }

    private fun failed() {
        pause()
        error = "Не удалось воспроизвести"
        release(active, source)
        source = null
        active = null
        loading = false
    }

    fun open(messageId: String, item: ChatAttachment) {
        val mediaKey = item.mediaKey(messageId)
        if (key == mediaKey && error == null) {
            if (loading) stop() else toggle()
            return
        }
        stop()
        message = messageId
        attachment = item
        key = mediaKey
        video = item as? ChatAttachment.Video
        duration = item.durationMs()
        loading = true
        pendingStart = PendingMediaAutoplay(routes.privateOutputIds())
        val attempt = serial
        work = scope.launch {
            val next = try { createPlayer() } catch (_: Exception) {
                failed()
                return@launch
            }
            val media = PlaybackSource(context, CompletedPlaybackOriginals.request(chat.id, mediaKey))
            preparing = media
            var owned = false
            try {
                next.setAudioAttributes(attributes)
                prepareSource(media, next, item is ChatAttachment.Audio, {
                    catalog.mediaUrl(chat, messageId, item)
                }) { n -> if (serial == attempt) percent = n }
                ensureActive()
                if (serial != attempt) return@launch
                active = next
                source = media
                owned = true
                loading = false
                duration = next.duration.coerceAtLeast(1)
                if (video != null) surface?.let(next::setSurface)
                next.setOnCompletionListener {
                    if (active === it) {
                        pause()
                        position = duration
                    }
                }
                next.setOnErrorListener { player, _, _ ->
                    if (active === player) failed()
                    true
                }
                startPending()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                if (attempt == serial) {
                    pendingStart = null
                    if (owned) failed()
                    loading = false
                    error = if (failure.message == "Media size") "Недостаточно места или файл больше 192 МБ"
                        else "Не удалось воспроизвести"
                }
            } finally {
                if (preparing === media) preparing = null
                if (!owned) release(next, media)
            }
        }
    }

    fun toggle() {
        if (error != null) {
            attachment?.let { open(message, it) }
            return
        }
        if (active == null) return
        if (playing) { pause(); return }
        // A new explicit tap may play on whichever output is selected now.
        pendingStart = PendingMediaAutoplay(routes.privateOutputIds())
        startPending()
    }

    private fun startPending() {
        val pending = pendingStart ?: return
        if (!pending.canStart(routes.privateOutputIds())) {
            pendingStart = null
            return
        }
        val player = active ?: return
        if (video != null && surface == null) return // Keep consent pending, and recheck when the surface binds.
        pendingStart = null
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        // Focus acquisition can cross an output change, before a queued removal reaches the main thread.
        if (!pending.canStart(routes.privateOutputIds())) {
            audio.abandonAudioFocusRequest(focus)
            return
        }
        try {
            if (position >= duration) player.seekTo(0L, MediaPlayer.SEEK_CLOSEST_SYNC)
            player.start()
            playing = true
        } catch (_: IllegalStateException) {
            audio.abandonAudioFocusRequest(focus)
            failed()
            return
        }
        tick?.cancel()
        tick = scope.launch {
            while (isActive && playing && player === active) {
                try { position = player.currentPosition.coerceIn(0, duration) }
                catch (_: IllegalStateException) { failed(); break }
                delay(240)
            }
        }
    }

    fun seek(fraction: Float) {
        val player = active ?: return
        position = (duration * fraction.coerceIn(0f, 1f)).toInt()
        try { player.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST) }
        catch (_: IllegalStateException) { failed() }
    }

    fun pause() {
        pendingStart = null
        tick?.cancel()
        if (playing) {
            playing = false
            runCatching { active?.pause() }
            audio.abandonAudioFocusRequest(focus)
        }
    }

    fun stop() {
        serial++
        preparing?.cancel()
        preparing = null
        work?.cancel()
        work = null
        pause()
        release(active, source)
        source = null
        active = null
        surface = null
        position = 0
        percent = -1
        key = null
        attachment = null
        video = null
        error = null
        loading = false
    }

    fun guard() = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause()
        }
    }

    fun observePendingRouteLoss(): () -> Unit = routes.observeRemovals { pendingStart?.onOutputsRemoved(it) }
}
