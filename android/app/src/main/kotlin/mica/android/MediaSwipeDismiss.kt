package mica.android

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** Dismiss an unzoomed viewer by deliberately dragging down. Leave other gestures to its children. */
internal fun Modifier.mediaSwipeToDismiss(
    motion: MediaDismissMotion, enabled: Boolean = true, onDismiss: () -> Unit
): Modifier = composed {
    val dismiss by rememberUpdatedState(onDismiss)
    // Keep the node attached when the pager takes over, or the child's drag would be canceled too.
    val owner by rememberUpdatedState(remember(enabled, motion) { if (enabled) Any() else null })
    val currentMotion by rememberUpdatedState(motion)
    Modifier.pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        val distance = 96.dp.toPx().coerceAtLeast(slop * 2f)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val initialOwner = owner ?: return@awaitEachGesture
            val target = currentMotion
            if (target.closing || down.type != PointerType.Touch || down.isConsumed ||
                currentEvent.changes.any { it.id != down.id && it.pressed }
            ) return@awaitEachGesture
            val gesture = MediaSwipeDismissPolicy(slop, distance)
            var released = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (initialOwner !== owner || pointer.isConsumed ||
                        event.changes.any { it.id != down.id && (it.pressed || it.previousPressed) }
                    ) break
                    val delta = pointer.position - pointer.previousPosition
                    if (!pointer.pressed) {
                        if (pointer.previousPressed && gesture.phase == MediaSwipeDismissPolicy.Phase.Downward) {
                            pointer.consume()
                            released = gesture.release(delta.x, delta.y)
                        }
                        break
                    }
                    when (gesture.move(delta.x, delta.y)) {
                        MediaSwipeDismissPolicy.Phase.Rejected -> break
                        MediaSwipeDismissPolicy.Phase.Downward -> {
                            pointer.consume()
                            target.drag(gesture.dragDistance)
                        }
                        MediaSwipeDismissPolicy.Phase.Tracking -> {
                            val final = awaitPointerEvent(PointerEventPass.Final)
                            if ((delta.x != 0f || delta.y != 0f) &&
                                final.changes.any { it.id == down.id && it.isConsumed }
                            ) break
                        }
                    }
                }
            } finally {
                target.settle(released) { dismiss() }
            }
        }
    }
}
