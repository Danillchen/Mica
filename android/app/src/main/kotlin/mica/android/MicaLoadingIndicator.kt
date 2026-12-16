package mica.android

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay

@Composable
internal fun MicaLoadingIndicator(
    modifier: Modifier = Modifier, diameter: Dp = 32.dp, color: Color = Palette.ink
) {
    var step by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(400)
            step = (step + 1) % 3
        }
    }
    val dots = List(3) { index ->
        animateColorAsState(if (step == index) color else Palette.disabled,
            tween(Motion.quick), label = "Loading")
    }
    Canvas(modifier.size(diameter).semantics {
        contentDescription = "Загрузка"
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    }) {
        dots.forEachIndexed { index, tint ->
            drawCircle(tint.value, size.width * .08f, Offset(size.width * (.2f + .3f * index), center.y))
        }
    }
}
