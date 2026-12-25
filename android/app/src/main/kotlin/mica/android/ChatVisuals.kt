package mica.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.*

internal enum class Symbol {
    Search, Menu, Close, Back, Pin, Unpin, Reply, Copy, Forward, Edit, Delete, Select, Check,
    Smile, Send, Clock, Down, Grip, Settings, Attachment, Poll, Folder, More, Arrow, Share, SelectText, Saved, Download, Refresh
}

@Composable
internal fun LineIcon(symbol: Symbol, size: Dp = 21.dp, color: Color = Palette.ink) {
    Canvas(Modifier.size(size)) {
        val unit = this.size.minDimension / 24f
        val weight = 1.65f * unit
        val stroke = Stroke(weight, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun point(x: Int, y: Int) = Offset(unit * x, unit * y)
        fun line(vararg coords: Int) {
            val path = Path()
            path.moveTo(coords[0] * unit, coords[1] * unit)
            for (i in 2 until coords.size step 2) path.lineTo(coords[i] * unit, coords[i + 1] * unit)
            drawPath(path, color, style = stroke)
        }
        fun dot(x: Int, y: Int) = drawCircle(color, 1.45f * unit, point(x, y))
        fun ring(x: Int, y: Int, r: Float) = drawCircle(color, r * unit, point(x, y), style = stroke)
        when (symbol) {
            Symbol.Share -> {
                ring(5, 12, 2.5f); ring(18, 5, 2.5f); ring(18, 19, 2.5f)
                line(7, 11, 16, 6); line(7, 13, 16, 18)
            }
            Symbol.SelectText -> {
                line(4, 8, 4, 5, 15, 5, 15, 8); line(9, 5, 9, 18); line(6, 18, 12, 18)
                line(17, 3, 21, 3); line(19, 3, 19, 21); line(17, 21, 21, 21)
            }
            Symbol.Download -> {
                line(12, 3, 12, 15); line(7, 10, 12, 15, 17, 10)
                line(4, 16, 4, 20, 20, 20, 20, 16)
            }
            Symbol.Saved -> line(6, 3, 18, 3, 18, 21, 12, 17, 6, 21, 6, 3)
            Symbol.Search -> { ring(10, 10, 7f); line(15, 15, 21, 21) }
            Symbol.Menu -> { dot(12, 5); dot(12, 12); dot(12, 19) }
            Symbol.More -> { dot(5, 12); dot(12, 12); dot(19, 12) }
            Symbol.Close -> { line(5, 5, 19, 19); line(5, 19, 19, 5) }
            Symbol.Back -> { line(11, 5, 4, 12, 11, 19); line(4, 12, 21, 12) }
            Symbol.Arrow -> { line(9, 6, 15, 12, 9, 18) }
            Symbol.Pin, Symbol.Unpin -> {
                line(8, 3, 16, 3, 16, 10, 19, 14, 5, 14, 8, 10, 8, 3)
                line(12, 14, 12, 21)
                if (symbol == Symbol.Unpin) line(3, 3, 21, 21)
            }
            Symbol.Reply -> { line(10, 5, 3, 12, 10, 19); line(4, 12, 15, 12, 20, 15, 21, 19) }
            Symbol.Forward -> { line(14, 5, 21, 12, 14, 19); line(20, 12, 9, 12, 4, 15, 3, 19) }
            Symbol.Copy -> { line(9, 8, 20, 8, 20, 21, 9, 21, 9, 8); line(15, 5, 15, 3, 4, 3, 4, 16, 6, 16) }
            Symbol.Edit -> { line(4, 16, 17, 3, 21, 7, 8, 20, 3, 21, 4, 16); line(14, 6, 18, 10) }
            Symbol.Delete -> { line(3, 6, 21, 6); line(9, 6, 9, 3, 15, 3, 15, 6); line(6, 6, 7, 21, 17, 21, 18, 6); line(10, 10, 10, 17); line(14, 10, 14, 17) }
            Symbol.Select -> { line(20, 12, 20, 21, 3, 21, 3, 4, 15, 4); line(7, 11, 11, 15, 21, 4) }
            Symbol.Check -> line(4, 12, 10, 18, 21, 6)
            Symbol.Smile -> {
                ring(12, 12, 9.5f); dot(9, 9); dot(15, 9)
                drawArc(color, 30f, 120f, false, point(7, 7), Size(unit * 10, unit * 10), style = stroke)
            }
            Symbol.Refresh -> {
                drawArc(color, 15f, 315f, false, point(4, 4), Size(unit * 16, unit * 16), style = stroke)
                line(14, 8, 19, 8, 19, 3)
            }
            Symbol.Clock -> { ring(12, 12, 9.5f); line(12, 6, 12, 12, 16, 14) }
            Symbol.Send -> { line(3, 4, 21, 12, 3, 20, 6, 12, 3, 4); line(6, 12, 14, 12) }
            Symbol.Down -> { line(5, 13, 12, 20, 19, 13); line(12, 4, 12, 20) }
            Symbol.Grip -> { line(5, 9, 19, 9); line(5, 15, 19, 15) }
            Symbol.Settings -> { line(3, 7, 7, 7); ring(10, 7, 3f); line(13, 7, 21, 7); line(3, 17, 12, 17); ring(15, 17, 3f); line(18, 17, 21, 17) }
            Symbol.Attachment -> {
                val path = Path().apply {
                    moveTo(19 * unit, 11 * unit)
                    lineTo(11 * unit, 19 * unit)
                    cubicTo(5 * unit, 25 * unit, -2 * unit, 16 * unit, 4 * unit, 11 * unit)
                    lineTo(12 * unit, 3 * unit)
                    cubicTo(16 * unit, -1 * unit, 22 * unit, 5 * unit, 18 * unit, 9 * unit)
                    lineTo(10 * unit, 17 * unit)
                    cubicTo(8 * unit, 19 * unit, 5 * unit, 16 * unit, 7 * unit, 14 * unit)
                    lineTo(14 * unit, 7 * unit)
                }
                drawPath(path, color, style = stroke)
            }
            Symbol.Poll -> { line(4, 3, 4, 21, 21, 21); line(9, 11, 9, 17); line(14, 5, 14, 17); line(19, 8, 19, 17) }
            Symbol.Folder -> line(3, 5, 10, 5, 12, 8, 21, 8, 21, 19, 3, 19, 3, 5)
        }
    }
}

@Composable
internal fun IconControl(symbol: Symbol, label: String, modifier: Modifier = Modifier,
                        color: Color = Palette.ink, enabled: Boolean = true, onClick: () -> Unit) =
    Control(label, onClick, modifier, enabled = enabled, shape = Metrics.pill) {
        LineIcon(symbol, color = if (enabled) color else Palette.disabled)
    }

@Composable
internal fun ChatBadge(chat: Chat, size: Dp = 40.dp) {
    Box(Modifier.size(size).clip(Metrics.pill).background(Palette.hover)
        .border(Metrics.hairline, Palette.line, Metrics.pill), contentAlignment = Alignment.Center) {
        ChatAvatar(chat)
    }
}
