package mica.android

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

internal object Palette {
    val canvas = Color(0xFF080808)
    val panel = Color(0xFF111111)
    val control = Color(0xFF191919)
    val hover = Color(0xFF242424)
    val line = Color(0xFF2C2C2C)
    val ink = Color(0xFFE6E6E6)
    val muted = Color(0xFF909090)
    val disabled = Color(0xFF555555)
    val danger = Color(0xFFFF5F57)
    val pending = Color(0xFFFEBC2E)
    val active = Color(0xFF28C840)
    val scrim = Color(0x99000000)
    val selection = TextSelectionColors(ink, Color(0x556E6E6E))
}

internal object Metrics {
    val hairline = Dp.Hairline
    val small = 4.dp
    val gap = 8.dp
    val inset = 12.dp
    val edge = 16.dp
    val touch = 44.dp
    val topBar = 54.dp
    val chatHeight = 72.dp
    val bubble = 18.dp
    val join = 5.dp
    val pill = CircleShape
    val compact = RoundedCornerShape(8.dp)
    val shape = RoundedCornerShape(12.dp)
    val large = RoundedCornerShape(16.dp)
}

internal object Motion {
    const val press = 100
    const val quick = 130
    const val normal = 160
    const val screen = 180
}

internal object Type {
    val mono = FontFamily(
        Font(R.font.jetbrains_mono_regular),
        Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
        Font(R.font.jetbrains_mono_bold, FontWeight.Bold)
    )
    val inter = FontFamily(
        Font(R.font.inter_regular),
        Font(R.font.inter_semibold, FontWeight.SemiBold),
        Font(R.font.inter_italic, FontWeight.Normal, FontStyle.Italic),
        Font(R.font.inter_semibold_italic, FontWeight.SemiBold, FontStyle.Italic)
    )
    val title = TextStyle(color = Palette.ink, fontFamily = mono, fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 22.sp)
    val label = TextStyle(color = Palette.ink, fontFamily = mono, fontSize = 13.sp, lineHeight = 18.sp)
    val metadata = TextStyle(color = Palette.muted, fontFamily = mono, fontSize = 11.sp, lineHeight = 16.sp)
    val body = TextStyle(color = Palette.ink, fontFamily = inter, fontSize = 16.sp, lineHeight = 22.sp)
    val sender = body.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val secondary = TextStyle(color = Palette.muted, fontFamily = inter, fontSize = 14.sp, lineHeight = 20.sp)
}

internal fun uiStyle(
    color: Color = Palette.ink, fontSize: TextUnit = 13.sp,
    fontWeight: FontWeight? = null, textAlign: TextAlign = TextAlign.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified, fontFamily: FontFamily = Type.mono
) = TextStyle(color = color, fontSize = fontSize, fontFamily = fontFamily,
    fontWeight = fontWeight, textAlign = textAlign, lineHeight = lineHeight)

@Composable
internal fun MimpTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTextSelectionColors provides Palette.selection, content = content)
}

@Composable
internal fun DividerLine(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(Palette.line, androidx.compose.ui.geometry.Offset.Zero,
            androidx.compose.ui.geometry.Offset(size.width, 0f), 1f)
    }
}

@Composable
internal fun StatusDot(color: Color, size: Dp = 7.dp) {
    Box(Modifier.size(size).background(color, CircleShape))
}

@Composable
internal fun WindowMark() {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(Palette.danger, 9.dp)
        StatusDot(Palette.pending, 9.dp)
        StatusDot(Palette.active, 9.dp)
    }
}

@Composable
internal fun ConnectionLabel(connection: Connection) {
    val color = when (connection) {
        Connection.Ready -> Palette.active
        Connection.Failed, Connection.Offline -> Palette.danger
        else -> Palette.pending
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusDot(color)
        BasicText(if (connection == Connection.Ready) "В сети" else connection.title,
            style = Type.metadata, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun Control(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    selected: Boolean = false, framed: Boolean = false, shape: androidx.compose.ui.graphics.Shape = Metrics.shape,
    content: @Composable BoxScope.() -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val hovered by source.collectIsHoveredAsState()
    val focused by source.collectIsFocusedAsState()
    val showFocus = enabled && focused
    val fill by animateColorAsState(
        when {
            enabled && (pressed || hovered || selected) -> Palette.hover
            framed -> Palette.control
            else -> Color.Transparent
        }, tween(Motion.press), label = "Action state"
    )
    Box(modifier.defaultMinSize(Metrics.touch, Metrics.touch).clip(shape)
        .background(fill)
        .then(when {
            showFocus -> Modifier.border(2.dp, Palette.ink, shape)
            framed || selected -> Modifier.border(Metrics.hairline, if (selected) Palette.muted else Palette.line, shape)
            else -> Modifier
        })
        .semantics { contentDescription = label }
        .hoverable(source, enabled)
        .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center, content = content)
}

@Composable
internal fun MenuRow(label: String, action: () -> Unit, modifier: Modifier = Modifier,
                     enabled: Boolean = true, destructive: Boolean = false, icon: Symbol? = null) {
    Control(label, action, modifier.fillMaxWidth(), enabled = enabled) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Metrics.inset, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.inset)) {
            val color = if (!enabled) Palette.disabled else if (destructive) Palette.danger else Palette.ink
            if (icon != null) LineIcon(icon, 18.dp, color)
            BasicText(label, style = Type.label.copy(color = color))
        }
    }
}
