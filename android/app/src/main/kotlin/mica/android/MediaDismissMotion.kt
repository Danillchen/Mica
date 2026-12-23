package mica.android

import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A gesture belongs to exactly one video or album page. Read per-frame values only in draw/layer blocks. */
@Stable
internal class MediaDismissMotion(private val scope: CoroutineScope) {
    private var offset by mutableFloatStateOf(0f)
    private var exit by mutableFloatStateOf(0f)
    private var settling: Job? = null
    private var origin = 0f
    private var dragging = false
    var closing = false
        private set

    fun drag(distance: Float) {
        if (closing) return
        if (!dragging) {
            settling?.cancel()
            origin = offset
            dragging = true
        }
        offset = (origin + distance).coerceAtLeast(0f)
    }

    fun settle(accepted: Boolean, dismiss: () -> Unit) {
        if (!dragging || closing) return
        dragging = false
        closing = accepted
        settling = scope.launch {
            if (accepted) {
                animate(0f, 1f, animationSpec = tween(Motion.normal, easing = FastOutLinearInEasing)) { value, _ ->
                    exit = value
                }
                dismiss()
            } else {
                animate(offset, 0f, animationSpec = tween(Motion.normal, easing = LinearOutSlowInEasing)) { value, _ ->
                    offset = value
                }
            }
        }
    }

    fun dispose() { settling?.cancel() }

    // Leave the gesture receiver stationary. In particular, scaling a pager must not change its touch slop.
    fun backdrop() = Modifier.drawBehind {
        val drag = mediaDragFraction(offset, size.height)
        drawRect(Palette.canvas, alpha = (1f - .86f * drag) * (1f - exit))
    }

    fun content() = Modifier.graphicsLayer {
        val drag = mediaDragFraction(offset, size.height)
        translationY = offset + size.height * .38f * exit
        scaleX = 1f - .18f * drag - .22f * exit
        scaleY = scaleX
        alpha = 1f - exit
    }

    fun chrome() = Modifier.graphicsLayer {
        alpha = (1f - offset / (100f * density)).coerceIn(0f, 1f) * (1f - exit)
    }
}

@Composable
internal fun rememberMediaDismissMotion(key: Any): MediaDismissMotion {
    // The viewer draws the scrim itself, so the chat is visible while pulling it down.
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        val previous = window?.attributes?.dimAmount
        window?.setDimAmount(0f)
        onDispose { if (previous != null) window?.setDimAmount(previous) }
    }
    val scope = rememberCoroutineScope()
    val motion = remember(key) { MediaDismissMotion(scope) }
    DisposableEffect(motion) { onDispose { motion.dispose() } }
    return motion
}
