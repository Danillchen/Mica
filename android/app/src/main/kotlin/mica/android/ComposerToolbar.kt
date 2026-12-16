package mica.android

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus

/** Preserve the selection manager's clipboard actions without covering the format controls. */
internal class ComposerToolbar : TextToolbar {
    private var labels by mutableStateOf(emptyList<String>())
    private var actions = emptyMap<String, () -> Unit>()
    override val status: TextToolbarStatus
        get() = if (labels.isEmpty()) TextToolbarStatus.Hidden else TextToolbarStatus.Shown

    override fun showMenu(
        rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?
    ) = showMenu(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested, null)

    override fun showMenu(
        rect: Rect, onCopyRequested: (() -> Unit)?, onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?, onSelectAllRequested: (() -> Unit)?, onAutofillRequested: (() -> Unit)?
    ) {
        actions = buildMap {
            onCopyRequested?.let { put("Копировать", it) }
            onPasteRequested?.let { put("Вставить", it) }
            onCutRequested?.let { put("Вырезать", it) }
            onSelectAllRequested?.let { put("Выбрать всё", it) }
            onAutofillRequested?.let { put("Автозаполнение", it) }
        }
        labels = actions.keys.toList()
    }

    override fun hide() {
        labels = emptyList()
        actions = emptyMap()
    }

    @Composable
    fun Actions() {
        if (labels.isEmpty()) return
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Metrics.small)) {
            labels.forEach { label ->
                MessageActionText(label, {
                    val action = actions[label]
                    hide()
                    action?.invoke()
                })
            }
        }
    }
}
