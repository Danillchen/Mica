package mica.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val attachmentGold =
    Color(0xFFF1C67B)

@Composable
internal fun AttachmentButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier.size(44.dp).clip(RoundedCornerShape(12.dp))
            .semantics { contentDescription = "Прикрепить вложение" }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        PaperclipIcon(attachmentGold.copy(alpha = if (enabled) 1f else 0.35f))
    }
}

@Composable
private fun PaperclipIcon(
    color: Color
) {

    Canvas(
        modifier = Modifier.size(24.dp)
    ) {

        val w = size.width
        val h = size.height

        val clip = Path().apply {

            moveTo(w * 0.73f, h * 0.28f)

            lineTo(w * 0.33f, h * 0.69f)

            cubicTo(
                w * 0.24f, h * 0.78f,
                w * 0.34f, h * 0.87f,
                w * 0.43f, h * 0.78f
            )

            lineTo(w * 0.85f, h * 0.36f)

            cubicTo(
                w * 1.04f, h * 0.17f,
                w * 0.79f, -h * 0.03f,
                w * 0.61f, h * 0.15f
            )

            lineTo(w * 0.14f, h * 0.62f)

            cubicTo(
                -w * 0.10f, h * 0.86f,
                w * 0.24f, h * 1.10f,
                w * 0.45f, h * 0.89f
            )

            lineTo(w * 0.87f, h * 0.47f)
        }

        drawPath(
            path = clip,
            color = color,
            style = Stroke(
                width = 1.7.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
internal fun AttachmentTypeIcon(
    type: OutgoingAttachmentType
) {

    Canvas(
        modifier = Modifier.size(22.dp)
    ) {

        val w = size.width
        val h = size.height

        val stroke = 1.5.dp.toPx()

        when (type) {

            OutgoingAttachmentType.Photo -> {

                drawRoundRect(
                    color = attachmentGold,
                    topLeft = Offset(
                        w * 0.10f,
                        h * 0.10f
                    ),
                    size = Size(
                        w * 0.80f,
                        h * 0.80f
                    ),
                    cornerRadius =
                        androidx.compose.ui.geometry
                            .CornerRadius(3.dp.toPx()),
                    style = Stroke(stroke)
                )

                drawCircle(
                    color = attachmentGold,
                    radius = w * 0.09f,
                    center = Offset(
                        w * 0.34f,
                        h * 0.32f
                    )
                )

                val mountains = Path().apply {

                    moveTo(w * 0.13f, h * 0.76f)
                    lineTo(w * 0.39f, h * 0.51f)
                    lineTo(w * 0.54f, h * 0.65f)
                    lineTo(w * 0.72f, h * 0.43f)
                    lineTo(w * 0.89f, h * 0.61f)
                }

                drawPath(
                    path = mountains,
                    color = attachmentGold,
                    style = Stroke(
                        width = stroke,
                        join = StrokeJoin.Round
                    )
                )
            }

            OutgoingAttachmentType.File -> {

                val outline = Path().apply {

                    moveTo(w * 0.20f, h * 0.08f)
                    lineTo(w * 0.58f, h * 0.08f)
                    lineTo(w * 0.83f, h * 0.33f)
                    lineTo(w * 0.83f, h * 0.92f)
                    lineTo(w * 0.20f, h * 0.92f)
                    close()

                    moveTo(w * 0.58f, h * 0.08f)
                    lineTo(w * 0.58f, h * 0.33f)
                    lineTo(w * 0.83f, h * 0.33f)
                }

                drawPath(
                    path = outline,
                    color = attachmentGold,
                    style = Stroke(
                        width = stroke,
                        join = StrokeJoin.Round
                    )
                )

                for (y in listOf(0.53f, 0.70f)) {

                    drawLine(
                        color = attachmentGold,
                        start = Offset(
                            w * 0.34f,
                            h * y
                        ),
                        end = Offset(
                            w * 0.68f,
                            h * y
                        ),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round
                    )
                }
            }
        }
    }
}