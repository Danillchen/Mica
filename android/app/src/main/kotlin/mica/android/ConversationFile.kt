package mica.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import mica.network.ChatAttachment
import java.util.Locale

internal enum class FileTransferState {
    Unavailable,
    Available,
    Downloading,
    Downloaded,
    Failed
}

internal object AttachmentFileInfo {

    fun extension(name: String): String {

        val suffix = name
            .substringAfterLast('.', "")
            .uppercase(Locale.ROOT)

        return suffix.takeIf {
            it.isNotEmpty() &&
                it.length <= 5 &&
                it.all { char ->
                    char in 'A'..'Z' ||
                        char in '0'..'9'
                }
        } ?: "FILE"
    }

    fun formatSize(bytes: Long?): String {

        if (bytes == null || bytes < 0) {
            return "Размер неизвестен"
        }

        val units = listOf(
            "Б",
            "КБ",
            "МБ",
            "ГБ",
            "ТБ",
            "ПБ",
            "ЭБ"
        )

        var value = bytes.toDouble()
        var index = 0

        while (
            value >= 1024.0 &&
            index < units.lastIndex
        ) {
            value /= 1024.0
            index++
        }

        val formatted =
            if (
                index == 0 ||
                value >= 100.0
            ) {
                String.format(
                    Locale.ROOT,
                    "%.0f",
                    value
                )
            } else {
                String.format(
                    Locale.ROOT,
                    "%.1f",
                    value
                ).removeSuffix(".0")
            }

        return formatted.replace('.', ',') +
            " " + units[index]
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConversationFile(
    attachment: ChatAttachment.File,
    modifier: Modifier = Modifier,
    transferState: FileTransferState =
        FileTransferState.Unavailable,
    progress: Float? = null,
    downloadedBytes: Long = 0L,
    totalBytes: Long? = null,
    downloadedFile:
        AttachmentFileLoader.DownloadedFile? = null,
    onAction: (() -> Unit)? = null
) {

    val context = LocalContext.current

    var menuVisible by remember(attachment.id, downloadedFile, transferState, onAction != null) {
        mutableStateOf(false)
    }

    val activity = remember(context) {
        findMicaActivity(context)
    }

    val canSave =
        transferState == FileTransferState.Downloaded &&
        onAction != null &&
        downloadedFile != null &&
        activity != null

    if (menuVisible && canSave) {

        FileContextMenu(
            name = attachment.name,

            onDismiss = {
                menuVisible = false
            },

            onOpen = {
                menuVisible = false
                onAction?.invoke()
            },

            onSave = {
                menuVisible = false

                activity.saveAttachment(downloadedFile)
            }
        )
    }

    val extension = remember(attachment.name) {
        AttachmentFileInfo.extension(
            attachment.name
        )
    }

    val sizeLabel = remember(attachment.size) {
        AttachmentFileInfo.formatSize(
            attachment.size
        )
    }

    val actionEnabled = onAction != null && (
        transferState == FileTransferState.Available ||
            transferState == FileTransferState.Downloaded ||
            transferState == FileTransferState.Failed
        )

    val subtitle = when (transferState) {

        FileTransferState.Downloading -> {

            val received =
                AttachmentFileInfo.formatSize(
                    downloadedBytes
                )

            val total =
                totalBytes?.let {
                    AttachmentFileInfo.formatSize(it)
                }

            val percent =
                progress?.let {
                    (it.coerceIn(0f, 1f) * 100)
                        .toInt()
                }

            when {
                percent != null && total != null ->
                    "$percent% · $received / $total"

                total != null ->
                    "$received / $total"

                downloadedBytes > 0 ->
                    "$received · Загрузка"

                else ->
                    "Подключение..."
            }
        }

        FileTransferState.Downloaded ->
            if (actionEnabled) "$sizeLabel · Открыть" else sizeLabel

        FileTransferState.Failed ->
            if (actionEnabled) "$sizeLabel · Повторить" else sizeLabel

        else -> sizeLabel
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(Metrics.shape)
            .background(
                Palette.control
            )
            .combinedClickable(
                enabled = actionEnabled,
                role = Role.Button,
                onClick = { onAction?.invoke() },
                onLongClick =
                    if (canSave) {
                        { menuVisible = true }
                    } else {
                        null
                    }
            )
            .padding(9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement =
            Arrangement.spacedBy(11.dp)
    ) {

        FileFormatIcon(
            extension = extension
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement =
                Arrangement.spacedBy(5.dp)
        ) {

            BasicText(
                text = attachment.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = uiStyle(
                    color = Palette.ink,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium
                )
            )

            BasicText(
                text = subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = uiStyle(
                    color =
                        if (
                            transferState ==
                            FileTransferState.Failed
                        ) {
                            Palette.danger
                        } else {
                            Palette.muted
                        },
                    fontSize = 12.sp
                )
            )
        }

        when (transferState) {

            FileTransferState.Downloading -> {
                MicaLoadingIndicator(
                    diameter = 25.dp
                )
            }

            FileTransferState.Available,
            FileTransferState.Failed -> {
                FileActionIcon(
                    downloaded = false
                )
            }

            FileTransferState.Downloaded -> {
                FileActionIcon(
                    downloaded = true
                )
            }

            FileTransferState.Unavailable -> Unit
        }
    }
}

@Composable
private fun FileFormatIcon(
    extension: String
) {

    Box(
        modifier = Modifier
            .size(46.dp)
            .clip(Metrics.shape)
            .background(
                Palette.ink.copy(alpha = 0.10f)
            ),
        contentAlignment = Alignment.Center
    ) {

        Canvas(
            modifier = Modifier.size(34.dp, 39.dp)
        ) {

            val w = size.width
            val h = size.height

            val left = w * 0.17f
            val right = w * 0.83f
            val top = h * 0.06f
            val bottom = h * 0.94f

            val foldX = w * 0.60f
            val foldY = h * 0.28f

            val stroke = 1.3.dp.toPx()

            val outline = Path().apply {

                moveTo(left, top)
                lineTo(foldX, top)
                lineTo(right, foldY)
                lineTo(right, bottom)
                lineTo(left, bottom)
                close()
            }

            drawPath(
                path = outline,
                color = Palette.ink,
                style = Stroke(width = stroke)
            )

            drawLine(
                color = Palette.ink,
                start = Offset(foldX, top),
                end = Offset(foldX, foldY),
                strokeWidth = stroke
            )

            drawLine(
                color = Palette.ink,
                start = Offset(foldX, foldY),
                end = Offset(right, foldY),
                strokeWidth = stroke
            )
        }

        BasicText(
            text = extension,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 10.dp),
            maxLines = 1,
            style = uiStyle(
                color = Palette.ink,
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

@Composable
private fun FileActionIcon(
    downloaded: Boolean
) {

    Canvas(
        modifier = Modifier
            .size(25.dp)
            .semantics {
                contentDescription =
                    if (downloaded)
                        "Открыть файл"
                    else
                        "Скачать файл"
            }
    ) {

        val w = size.width
        val h = size.height
        val stroke = 1.7.dp.toPx()

        fun line(
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float
        ) {

            drawLine(
                color = Palette.ink,
                start = Offset(w * x1, h * y1),
                end = Offset(w * x2, h * y2),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
        }

        if (downloaded) {

            line(0.20f, 0.50f, 0.42f, 0.72f)
            line(0.42f, 0.72f, 0.82f, 0.28f)

        } else {

            line(0.50f, 0.12f, 0.50f, 0.65f)
            line(0.27f, 0.43f, 0.50f, 0.66f)
            line(0.73f, 0.43f, 0.50f, 0.66f)

            line(0.18f, 0.76f, 0.18f, 0.88f)
            line(0.18f, 0.88f, 0.82f, 0.88f)
            line(0.82f, 0.88f, 0.82f, 0.76f)
        }
    }
}

internal fun findMicaActivity(
    context: Context
): MainActivity? {

    var current = context

    while (current is ContextWrapper) {

        if (current is MainActivity) {
            return current
        }

        val next = current.baseContext

        if (next === current) break

        current = next
    }

    return current as? MainActivity
}

@Composable
private fun FileContextMenu(
    name: String,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onSave: () -> Unit
) {

    Dialog(
        onDismissRequest = onDismiss
    ) {

        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                .clip(Metrics.shape)
                .background(Palette.control)
                .padding(vertical = 8.dp)
        ) {

            BasicText(
                text = name,
                modifier = Modifier.padding(
                    horizontal = 18.dp,
                    vertical = 12.dp
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = uiStyle(
                    color = Palette.muted,
                    fontSize = 13.sp
                )
            )

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(
                        Palette.ink.copy(alpha = 0.10f)
                    )
            )

            FileMenuAction(
                title = "Открыть",
                onClick = onOpen
            )

            FileMenuAction(
                title = "Сохранить как…",
                onClick = onSave
            )
        }
    }
}

@Composable
private fun FileMenuAction(
    title: String,
    onClick: () -> Unit
) {

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClick = onClick
            )
            .padding(
                horizontal = 18.dp,
                vertical = 15.dp
            )
    ) {

        BasicText(
            text = title,
            style = uiStyle(
                color = Palette.ink,
                fontSize = 15.sp
            )
        )
    }
}