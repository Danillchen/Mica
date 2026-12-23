package mica.android

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.roundToInt

/** Coordinates are read on demand. Scrolling does not write Compose state for every message. */
@Stable
internal class MessageMenuAnchor(val id: String, val outgoing: Boolean) {
    private var layout: LayoutCoordinates? = null
    var pressedPhoto: mica.network.ChatAttachment.Photo? = null
        private set

    fun target(photo: mica.network.ChatAttachment.Photo?): Boolean {
        pressedPhoto = photo
        return capture()
    }
    var bounds by mutableStateOf(Rect.Zero)
        private set

    fun placed(coordinates: LayoutCoordinates, active: Boolean) {
        layout = coordinates
        if (active) capture()
    }

    private fun capture(): Boolean {
        val source = layout?.takeIf { it.isAttached } ?: return false
        val visible = source.boundsInWindow()
        if (visible.isEmpty) return false
        val origin = source.positionOnScreen().takeIf { it.isFinite }?.minus(source.positionInWindow())
            ?: Offset.Zero
        if (!origin.isFinite) return false
        bounds = visible.translate(origin)
        return true
    }
}

/** A separate focusable window keeps Back, accessibility and outside taps inside the menu. */
@Composable
internal fun FloatingMessageMenu(
    anchor: MessageMenuAnchor,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) = key(anchor) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false
    )) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        LaunchedEffect(window) { window?.setDimAmount(0f) }
        val entrance = remember { Animatable(0f) }
        LaunchedEffect(Unit) { entrance.animateTo(1f, tween(Motion.quick, easing = LinearOutSlowInEasing)) }
        var rootOrigin by remember { mutableStateOf(Offset.Zero) }
        var safeOrigin by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().onGloballyPositioned { rootOrigin = it.positionOnScreen().takeIf { p -> p.isFinite } ?: Offset.Zero }) {
            Box(Modifier.matchParentSize().drawBehind {
                val bubble = anchor.bounds.translate(-rootOrigin)
                val path = Path().apply {
                    addRoundRect(RoundRect(bubble, CornerRadius(Metrics.bubble.toPx())))
                }
                clipPath(path, ClipOp.Difference) {
                    drawRect(Palette.scrim, alpha = .78f * entrance.value)
                }
            }.semantics { contentDescription = "Закрыть" }
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onDismiss))
            Layout(
                modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(Metrics.gap)
                    .onGloballyPositioned { safeOrigin = it.positionOnScreen().takeIf { p -> p.isFinite } ?: it.positionInWindow() },
                content = {
                    Column(Modifier.fillMaxWidth().semantics { paneTitle = "Действия с сообщением" },
                        verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
                }
            ) { children, constraints ->
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                val b = anchor.bounds.translate(-safeOrigin)
                val position = placeMessageMenu(
                    width, height, b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt(),
                    anchor.outgoing, 280.dp.roundToPx(), 288.dp.roundToPx(), Metrics.gap.roundToPx()
                )
                val popup = children.single().measure(Constraints(
                    minWidth = position.width, maxWidth = position.width, maxHeight = position.availableHeight
                ))
                layout(width, height) {
                    popup.placeWithLayer(position.x, position.top(popup.height)) {
                        transformOrigin = TransformOrigin(if (anchor.outgoing) .9f else .1f, if (position.above) 1f else 0f)
                        scaleX = .94f + .06f * entrance.value
                        scaleY = scaleX
                        alpha = entrance.value
                    }
                }
            }
        }
    }
}
