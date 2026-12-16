package mica.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal fun avatarBrush(id: String): Brush {
    val colors = when (Math.floorMod(id.hashCode(), 5)) {
        0 -> listOf(Color(0xFF595273), Color(0xFF332E43))
        1 -> listOf(Color(0xFF8C593F), Color(0xFF482E26))
        2 -> listOf(Color(0xFF446661), Color(0xFF233C3A))
        3 -> listOf(Color(0xFF485D76), Color(0xFF293646))
        else -> listOf(Color(0xFF756042), Color(0xFF403322))
    }
    return Brush.linearGradient(colors)
}

@Composable
internal fun ChatMenuButton(open: () -> Unit) {
    Canvas(Modifier.size(44.dp).clip(CircleShape).semantics { contentDescription = "Меню переписки" }
        .clickable(role = Role.Button, onClick = open)) {
        for (i in -1..1) drawCircle(Color(0xFFEDE6DC), 1.9.dp.toPx(), center + Offset(0f, i * 7.dp.toPx()))
    }
}

@Composable
internal fun SmileButton(open: () -> Unit) {
    Canvas(Modifier.size(42.dp, 48.dp).clip(CircleShape).semantics { contentDescription = "Эмодзи и стикеры" }
        .clickable(role = Role.Button, onClick = open)) {
        val color = Color(0xFFD8BE93)
        val radius = 11.dp.toPx()
        val stroke = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(color, radius, center, style = stroke)
        for (i in listOf(-1, 1)) drawCircle(color, 1.3.dp.toPx(), center + Offset(i * 3.7.dp.toPx(), -2.8.dp.toPx()))
        drawArc(color, 30f, 120f, false, center - Offset(radius * .52f, radius * .51f),
            Size(radius * 1.04f, radius * 1.04f), style = stroke)
    }
}

@Composable
internal fun ConversationBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.linearGradient(listOf(Color(0xFF171614), Color(0xFF101113), Color(0xFF191716))))
        val step = 52.dp.toPx()
        val tint = Color(0x0CF1C67B)
        for (row in 0..(size.height / step).toInt()) {
            for (col in 0..(size.width / step).toInt()) {
                val origin = Offset((col + if (row % 2 == 0) .2f else .7f) * step, (row + .4f) * step)
                if ((row * 3 + col * 5) % 7 == 1) {
                    val r = 3.2.dp.toPx()
                    drawLine(tint, origin - Offset(r, 0f), origin + Offset(r, 0f), 1.dp.toPx())
                    drawLine(tint, origin - Offset(0f, r), origin + Offset(0f, r), 1.dp.toPx())
                } else drawCircle(tint, 1.2.dp.toPx(), origin)
            }
        }
    }
}
