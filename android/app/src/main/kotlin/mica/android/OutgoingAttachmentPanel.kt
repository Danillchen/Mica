package mica.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val panelGold =
    Palette.ink

private val panelInk =
    Palette.ink

private val panelMuted =
    Palette.muted

@Composable
internal fun OutgoingAttachmentPanel(
    attachments: List<OutgoingAttachment>,
    modifier: Modifier = Modifier,
    removalEnabled: Boolean = true,
    onRemove: (String) -> Unit
) {

    if (attachments.isEmpty()) return

    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Palette.panel
            ),
        contentPadding = PaddingValues(
            horizontal = 12.dp,
            vertical = 8.dp
        ),
        horizontalArrangement =
            Arrangement.spacedBy(8.dp),
        verticalAlignment =
            Alignment.CenterVertically
    ) {

        itemsIndexed(
            items = attachments,
            key = { _, attachment -> attachment.id }
        ) { index, attachment ->

            OutgoingAttachmentCard(
                attachment = attachment,
                removalEnabled = removalEnabled,
                removalLabel = outgoingAttachmentRemovalLabel(index, attachments.size, attachment.name),
                onRemove = {
                    onRemove(attachment.id)
                }
            )
        }
    }
}

@Composable
private fun OutgoingAttachmentCard(
    attachment: OutgoingAttachment,
    removalEnabled: Boolean,
    removalLabel: String,
    onRemove: () -> Unit
) {

    Box {

        when (attachment.type) {

            OutgoingAttachmentType.Photo -> {

                OutgoingPhotoPreview(
                    attachment = attachment
                )
            }

            OutgoingAttachmentType.File, OutgoingAttachmentType.Video, OutgoingAttachmentType.Voice -> {

                OutgoingDocumentCard(
                    attachment = attachment
                )
            }
        }

        if (removalEnabled) {

            AttachmentRemoveButton(
                modifier = Modifier
                    .align(Alignment.TopEnd),
                label = removalLabel,
                onClick = onRemove
            )
        }
    }
}

@Composable
private fun OutgoingDocumentCard(
    attachment: OutgoingAttachment
) {

    val extension =
        AttachmentFileInfo.extension(
            attachment.name
        ).ifBlank {
            "FILE"
        }.uppercase(
            java.util.Locale.ROOT
        ).take(5)

    val sizeLabel =
        if (attachment.size != null) {

            AttachmentFileInfo.formatSize(
                attachment.size
            )

        } else {

            "Размер неизвестен"
        }

    val shape = Metrics.shape

    Row(
        modifier = Modifier
            .width(204.dp)
            .height(76.dp)
            .clip(shape)
            .background(
                Palette.control
            )
            .border(
                width = 1.dp,
                color = panelGold.copy(
                    alpha = 0.12f
                ),
                shape = shape
            )
            .padding(
                start = 9.dp,
                end = 42.dp,
                top = 9.dp,
                bottom = 9.dp
            ),
        verticalAlignment =
            Alignment.CenterVertically,
        horizontalArrangement =
            Arrangement.spacedBy(9.dp)
    ) {

        Box(
            modifier = Modifier
                .width(38.dp)
                .height(48.dp)
                .clip(
                    Metrics.shape
                )
                .background(
                    panelGold.copy(
                        alpha = 0.10f
                    )
                ),
            contentAlignment =
                Alignment.Center
        ) {

            BasicText(
                text = extension,
                maxLines = 1,
                style = uiStyle(
                    color = panelGold,
                    fontSize = 10.sp,
                    fontWeight =
                        FontWeight.SemiBold
                )
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement =
                Arrangement.spacedBy(4.dp)
        ) {

            BasicText(
                text = attachment.name,
                maxLines = 2,
                overflow =
                    TextOverflow.Ellipsis,
                style = uiStyle(
                    color = panelInk,
                    fontSize = 12.sp,
                    lineHeight = 15.sp
                )
            )

            BasicText(
                text = sizeLabel,
                maxLines = 1,
                overflow =
                    TextOverflow.Ellipsis,
                style = uiStyle(
                    color = panelMuted,
                    fontSize = 10.sp
                )
            )
        }
    }
}

@Composable
private fun AttachmentRemoveButton(
    modifier: Modifier = Modifier,
    label: String,
    onClick: () -> Unit
) {

    Box(
        modifier = modifier
            .size(44.dp)
            .semantics {
                contentDescription = label
            }
            .clickable(
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment =
            Alignment.TopEnd
    ) {

        Box(
            modifier = Modifier
                .padding(4.dp)
                .size(22.dp)
                .clip(Metrics.shape)
                .background(
                    Palette.scrim
                ),
            contentAlignment =
                Alignment.Center
        ) {

            Canvas(
                modifier = Modifier.size(10.dp)
            ) {

                val stroke =
                    1.5.dp.toPx()

                drawLine(
                    color = Palette.ink,
                    start = Offset(
                        size.width * 0.15f,
                        size.height * 0.15f
                    ),
                    end = Offset(
                        size.width * 0.85f,
                        size.height * 0.85f
                    ),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )

                drawLine(
                    color = Palette.ink,
                    start = Offset(
                        size.width * 0.85f,
                        size.height * 0.15f
                    ),
                    end = Offset(
                        size.width * 0.15f,
                        size.height * 0.85f
                    ),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}