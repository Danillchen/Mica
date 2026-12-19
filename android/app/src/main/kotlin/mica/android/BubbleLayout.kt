package mica.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.*
import java.time.ZoneId
import kotlin.math.ceil

internal fun sameMessageRun(
    previous: ConversationMessage?, next: ConversationMessage?, group: Boolean,
    zone: ZoneId = ZoneId.systemDefault()
): Boolean {
    if (previous == null || next == null || previous.removed || next.removed) return false
    if (previous.outgoing != next.outgoing || previous.senderId != next.senderId) return false
    if (group && !next.outgoing && next.senderId == null) return false
    if (previous.extras.sticker != null || next.extras.sticker != null) return false
    val start = previous.time ?: return false
    val end = next.time ?: return false
    return start > 0 && end >= start && end - start <= 5 * 60_000L &&
        messageDay(start, zone) == messageDay(end, zone)
}

internal fun bubbleShape(outgoing: Boolean, joinedAbove: Boolean, joinedBelow: Boolean): RoundedCornerShape {
    val round = Metrics.bubble
    val near = if (joinedAbove) Metrics.join else round
    val foot = if (joinedBelow) Metrics.join else 3.dp
    return if (outgoing) RoundedCornerShape(round, near, foot, round)
        else RoundedCornerShape(near, round, round, foot)
}

// A small curved extension sits outside the clipped content only at the end of a run.
internal fun Modifier.bubbleTail(outgoing: Boolean, color: Color): Modifier = drawWithCache {
    val h = size.height
    val side = if (outgoing) size.width else 0f
    val direction = if (outgoing) 1f else -1f
    val unit = 1.dp.toPx()
    fun x(value: Float) = side + direction * unit * value
    val path = Path().apply {
        moveTo(side, h - 13 * unit)
        cubicTo(side, h - 5 * unit, x(2f), h - 2 * unit, x(6.5f), h)
        cubicTo(x(3f), h + unit * .3f, x(-1.5f), h, x(-6f), h - .5f * unit)
        lineTo(x(-6f), h - 13 * unit)
        close()
    }
    onDrawBehind { drawPath(path, color) }
}

private class LastLine {
    var result: TextLayoutResult? = null
}

/** Measure the time independently. Reserve space only on the final line of a plain message. */
@Composable
internal fun StampedText(text: String, stamp: @Composable () -> Unit) {
    val line = remember(text) { LastLine() }
    Layout(content = {
        BasicText(text, style = Type.body, onTextLayout = { line.result = it })
        Box { stamp() }
    }) { children, constraints ->
        val relaxed = constraints.copy(minWidth = 0, minHeight = 0)
        val body = children[0].measure(relaxed)
        val time = children[1].measure(relaxed)
        val result = line.result
        val last = (result?.lineCount ?: 1) - 1
        val rtl = result != null && result.getParagraphDirection(result.getLineStart(last)) == ResolvedTextDirection.Rtl
        val end = if (result == null) body.width else ceil(result.getLineRight(last)).toInt()
        val desired = end + Metrics.gap.roundToPx() + time.width
        val separate = rtl || desired > constraints.maxWidth
        val width = constraints.constrainWidth(maxOf(body.width, if (separate) time.width else desired))
        val height = constraints.constrainHeight(if (separate) body.height + time.height else maxOf(body.height, time.height))
        layout(width, height) {
            body.place(0, 0)
            time.place(width - time.width, height - time.height)
        }
    }
}
