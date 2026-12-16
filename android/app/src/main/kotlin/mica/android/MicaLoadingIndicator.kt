package mica.android

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun MicaLoadingIndicator(
    modifier: Modifier = Modifier,
    diameter: Dp = 32.dp,
    color: Color = Color(0xFFF1C67B)
) {

    val transition = rememberInfiniteTransition(
        label = "mica-loading"
    )

    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = 2400,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "mica-rotation"
    )

    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = 1200,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "mica-pulse"
    )

    Canvas(
        modifier
            .size(diameter)
            .semantics {
                contentDescription = "Загрузка"
            }
    ) {

        val side = size.minDimension
        val center = Offset(
            size.width / 2f,
            size.height / 2f
        )

        val orbit = side * 0.25f

        rotate(
            degrees = rotation,
            pivot = center
        ) {

            repeat(4) { index ->

                val angle =
                    index * PI / 2.0

                val wave = (
                    (
                        sin(
                            (
                                phase -
                                    index * 0.25f
                            ) * 2.0 * PI
                        ) + 1.0
                    ) / 2.0
                ).toFloat()

                val radius =
                    side * (0.09f + wave * 0.045f)

                val x = center.x +
                    cos(angle).toFloat() * orbit

                val y = center.y +
                    sin(angle).toFloat() * orbit

                val diamond = Path().apply {

                    moveTo(x, y - radius)

                    lineTo(
                        x + radius,
                        y
                    )

                    lineTo(
                        x,
                        y + radius
                    )

                    lineTo(
                        x - radius,
                        y
                    )

                    close()
                }

                drawPath(
                    path = diamond,
                    color = color.copy(
                        alpha = 0.25f + wave * 0.75f
                    )
                )
            }
        }
    }
}