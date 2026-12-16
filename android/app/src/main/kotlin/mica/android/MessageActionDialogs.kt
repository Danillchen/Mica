package mica.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

private val actionGold = Color(0xFFF1C67B)
private val actionInk = Color(0xFFF3EFEB)
private val actionMuted = Color(0xFFC7BDB4)

@Composable
internal fun MessageActionText(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    BasicText(
        label, modifier.clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 10.dp),
        style = TextStyle(color = if (enabled) actionGold else actionMuted, fontSize = 13.sp)
    )
}

@Composable
private fun MessageActionCard(pane: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.fillMaxWidth().clip(shape).background(Color(0xFF211F1D))
                .border(1.dp, actionGold.copy(alpha = 0.20f), shape).padding(10.dp)
                .semantics { paneTitle = pane },
            content = content
        )
    }
}

@Composable
internal fun MessageContextMenu(
    rights: MessageActionRights,
    reactions: mica.network.ReactionSummary,
    onReact: ((String) -> Unit)?,
    onDetails: () -> Unit,
    onPin: (() -> Unit)?,
    onPack: (() -> Unit)?,
    pinned: Boolean,
    onDismiss: () -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onForward: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onSelect: () -> Unit
) {
    MessageActionCard("Действия с сообщением", onDismiss) {
        if (onReact != null) ReactionPicker(reactions.mine) { onDismiss(); onReact(it) }
        val actions = listOfNotNull(
            ("Кто отреагировал" to onDetails).takeIf { reactions.counts.isNotEmpty() },
            ("Ответить" to onReply).takeIf { rights.reply },
            ("Копировать" to onCopy).takeIf { rights.copy },
            ("Переслать" to onForward).takeIf { rights.forward },
            ("Изменить" to onEdit).takeIf { rights.edit },
            ("Удалить" to onDelete).takeIf { rights.delete },
            onPin?.let { (if (pinned) "Открепить" else "Закрепить") to it },
            onPack?.let { "Открыть набор" to it },
            ("Выбрать" to onSelect).takeIf { rights.select }
        )
        actions.forEach { (label, action) ->
            MessageActionText(label, { onDismiss(); action() }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun ForwardDestinationDialog(
    chats: List<Chat>,
    onDismiss: () -> Unit,
    onConfirm: (Chat) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var destination by remember { mutableStateOf<Chat?>(null) }
    val writable = remember(chats) { chats.filter { it.canWriteMessages() }.sortedByDescending { it.isSelf } }
    MessageActionCard("Пересылка сообщений", onDismiss) {
        BasicText("Переслать в чат", Modifier.padding(9.dp), style = TextStyle(color = actionInk, fontSize = 17.sp))
        BasicTextField(
            value = query,
            onValueChange = { query = it; destination = null },
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                .background(Color(0xFF302B25)).padding(10.dp),
            textStyle = TextStyle(color = actionInk, fontSize = 15.sp),
            cursorBrush = SolidColor(actionGold),
            singleLine = true,
            decorationBox = { field ->
                Box {
                    if (query.isEmpty()) BasicText("Поиск по чатам", style = TextStyle(color = actionMuted, fontSize = 15.sp))
                    field()
                }
            }
        )
        val filtered = writable.matching(query)
        if (filtered.isEmpty()) {
            BasicText("Чаты не найдены", Modifier.padding(9.dp), style = TextStyle(color = actionMuted, fontSize = 14.sp))
        }
        LazyColumn(Modifier.heightIn(max = 300.dp)) {
            items(filtered, key = { it.id }) { chat ->
                MessageActionText(
                    chat.title,
                    { destination = chat },
                    Modifier.fillMaxWidth().background(
                        if (destination?.id == chat.id) actionGold.copy(alpha = 0.13f) else Color.Transparent
                    )
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            MessageActionText("Отмена", onDismiss)
            MessageActionText("Переслать", { destination?.let(onConfirm) }, enabled = destination != null)
        }
    }
}

@Composable
internal fun DeleteMessagesDialog(count: Int, forEveryone: Boolean, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    MessageActionCard("Удаление сообщений", onDismiss) {
        BasicText(if (count == 1) "Удалить сообщение?" else "Удалить сообщения ($count)?",
            Modifier.padding(9.dp), style = TextStyle(color = actionInk, fontSize = 17.sp))
        MessageActionText("Удалить у себя", { onConfirm(false) }, Modifier.fillMaxWidth())
        if (forEveryone) MessageActionText("Удалить у всех", { onConfirm(true) }, Modifier.fillMaxWidth())
        MessageActionText("Отмена", onDismiss, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun MessageComposerMode(
    title: String,
    preview: String,
    onCancel: () -> Unit,
    onJump: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF241F1A)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)
            .clickable(enabled = onJump != null, onClick = { onJump?.invoke() })
            .padding(vertical = 8.dp)) {
            BasicText(title, style = TextStyle(color = actionGold, fontSize = 13.sp))
            BasicText(preview, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = actionMuted, fontSize = 13.sp))
        }
        MessageActionText("Отмена", onCancel)
    }
}
