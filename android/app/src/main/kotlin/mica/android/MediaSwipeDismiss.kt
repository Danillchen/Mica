package mica.android

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** Dismiss an unzoomed viewer by deliberately dragging down. Leave other gestures to its children. */
internal fun Modifier.mediaSwipeToDismiss(
    enabled: Boolean = true, gestureKey: Any? = Unit, onDismiss: () -> Unit
): Modifier {
    return composed {
        val dismiss by rememberUpdatedState(onDismiss)
        // A disabled (or replaced) viewer invalidates this gesture without detaching the
        // ancestor pointer node. Detaching mid-scroll also cancels the child pager's drag.
        val currentOwner by rememberUpdatedState(remember(enabled, gestureKey) { if (enabled) Any() else null })
        Modifier.pointerInput(Unit) {
            val slop = viewConfiguration.touchSlop
            val distance = 96.dp.toPx().coerceAtLeast(slop * 2f)
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val owner = currentOwner ?: return@awaitEachGesture
                if (down.type != PointerType.Touch || down.isConsumed ||
                    currentEvent.changes.any { it.id != down.id && it.pressed }
                ) return@awaitEachGesture

                val gesture = MediaSwipeDismissPolicy(slop, distance)
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                    // Compose marks synthetic up from ACTION_CANCEL as consumed. A second touch
                    // invalidates this entire gesture, even if it is lifted again before release.
                    if (owner !== currentOwner || pointer.isConsumed || event.changes.any { it.id != down.id && (it.pressed || it.previousPressed) }) {
                        gesture.cancel()
                        return@awaitEachGesture
                    }
                    val delta = pointer.position - pointer.previousPosition
                    if (!pointer.pressed) {
                        if (pointer.previousPressed && gesture.phase == MediaSwipeDismissPolicy.Phase.Downward) {
                            pointer.consume()
                            if (gesture.release(delta.x, delta.y)) dismiss()
                        }
                        return@awaitEachGesture
                    }

                    when (gesture.move(delta.x, delta.y)) {
                        MediaSwipeDismissPolicy.Phase.Rejected -> return@awaitEachGesture
                        MediaSwipeDismissPolicy.Phase.Downward -> pointer.consume()
                        MediaSwipeDismissPolicy.Phase.Tracking -> {
                            // A child (e.g. the horizontal pager) can claim movement before lock.
                            val final = awaitPointerEvent(PointerEventPass.Final)
                            if ((delta.x != 0f || delta.y != 0f) &&
                                final.changes.any { it.id == down.id && it.isConsumed }
                            ) {
                                gesture.cancel()
                                return@awaitEachGesture
                            }
                        }
                    }
                }
            }
        }
    }
}
