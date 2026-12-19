package mica.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MessageActionText(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Control(label, onClick, modifier, enabled) {
        BasicText(label, Modifier.padding(horizontal = Metrics.gap, vertical = 6.dp),
            style = Type.label.copy(color = if (enabled) Palette.ink else Palette.disabled))
    }
}

@Composable
internal fun ActionPanel(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = close)
    val limit = LocalConfiguration.current.screenHeightDp.dp * .58f
    Column(Modifier.fillMaxWidth().heightIn(max = limit).background(Palette.panel)
        .semantics { paneTitle = title }) {
        DividerLine()
        Row(Modifier.fillMaxWidth().padding(start = Metrics.edge, end = Metrics.small),
            verticalAlignment = Alignment.CenterVertically) {
            BasicText(title, Modifier.weight(1f), style = Type.label)
            IconControl(Symbol.Close, "Закрыть", onClick = close)
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(start = Metrics.gap, end = Metrics.gap, bottom = Metrics.gap), content = content)
    }
}

private data class MessageAction(val label: String, val icon: Symbol, val invoke: () -> Unit)

@Composable
internal fun MessageContextMenu(
    rights: MessageActionRights,
    reactions: mica.network.ReactionSummary,
    reactionPending: Boolean,
    onReact: ((String) -> Boolean)?,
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
    onSelect: () -> Unit,
    onSave: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onSelectText: (() -> Unit)? = null
) {
    ActionPanel("Действия с сообщением", onDismiss) {
        if (reactionPending || onReact != null) {
            if (reactionPending) ReactionPendingHint()
            ReactionPicker(reactions.mine, enabled = !reactionPending && onReact != null) {
                if (!reactionPending && onReact?.invoke(it) == true) onDismiss()
            }
        }
        val actions = listOfNotNull(
            MessageAction("Ответить", Symbol.Reply, onReply).takeIf { rights.reply },
            MessageAction("Копировать", Symbol.Copy, onCopy).takeIf { rights.copy },
            MessageAction("Переслать", Symbol.Forward, onForward).takeIf { rights.forward },
            MessageAction("Изменить", Symbol.Edit, onEdit).takeIf { rights.edit },
            onPin?.let { MessageAction(if (pinned) "Открепить" else "Закрепить",
                if (pinned) Symbol.Unpin else Symbol.Pin, it) },
            MessageAction("Выбрать", Symbol.Select, onSelect).takeIf { rights.select },
            MessageAction("Кто отреагировал", Symbol.Smile, onDetails).takeIf { reactions.counts.isNotEmpty() },
            onPack?.let { MessageAction("Открыть набор", Symbol.Folder, it) },
            MessageAction("Удалить", Symbol.Delete, onDelete).takeIf { rights.delete },
            onSave?.let { MessageAction("В избранное", Symbol.Folder, it) },
            onSelectText?.let { MessageAction("Выделить текст", Symbol.Select, it) },
            onShare?.let { MessageAction("Поделиться", Symbol.Arrow, it) }
        )
        val columns = if (LocalConfiguration.current.screenWidthDp >= 520) 3 else 2
        actions.chunked(columns).forEach { group ->
            Row(Modifier.fillMaxWidth()) {
                group.forEach { item ->
                    MenuRow(item.label, { onDismiss(); item.invoke() }, Modifier.weight(1f),
                        destructive = item.icon == Symbol.Delete, icon = item.icon)
                }
                repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun ForwardDestinationScreen(
    chats: List<Chat>,
    notice: String?,
    pending: Boolean,
    canConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var selection by remember { mutableStateOf(ForwardRecipientSelection()) }
    val latestChats by rememberUpdatedState(chats)
    val latestPending by rememberUpdatedState(pending)
    val latestCanConfirm by rememberUpdatedState(canConfirm)
    val latestConfirm by rememberUpdatedState(onConfirm)
    val observed = selection
    val current = observed.resolve(chats, Chat::id, Chat::canWriteMessages)
    if (current.selection !== observed) SideEffect {
        if (selection === observed) selection = current.selection
    }
    val writable = remember(chats) { chats.filter { it.canWriteMessages() }.sortedByDescending { it.isSelf } }
    WorkspacePane("Переслать в чат", onDismiss) {
        SearchField(query, "Поиск по чатам") {
            if (!latestPending) { query = it; selection = ForwardRecipientSelection() }
        }
        val filtered = remember(writable, query) { writable.matching(query) }
        if (filtered.isEmpty()) BasicText("Чаты не найдены", style = Type.secondary)
        LazyColumn(Modifier.weight(1f)) {
            items(filtered, key = { it.id }) { chat ->
                val chosen = current.recipient?.id == chat.id
                Control(chat.title, {
                    if (!latestPending) selection = ForwardRecipientSelection(chat.id)
                        .resolve(latestChats, Chat::id, Chat::canWriteMessages).selection
                }, Modifier.fillMaxWidth(), enabled = !pending, selected = chosen) {
                    Row(Modifier.fillMaxWidth().padding(Metrics.gap),
                        horizontalArrangement = Arrangement.spacedBy(Metrics.inset),
                        verticalAlignment = Alignment.CenterVertically) {
                        ChatBadge(chat, 34.dp)
                        BasicText(chat.title, Modifier.weight(1f), style = Type.label, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                        if (chosen) LineIcon(Symbol.Check)
                    }
                }
                DividerLine()
            }
        }
        DividerLine()
        if (notice != null) {
            BasicText(notice,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Type.secondary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            MessageActionText("Отмена", onDismiss)
            MessageActionText("Переслать", {
                if (!latestCanConfirm) return@MessageActionText
                val confirmed = selection.resolve(latestChats, Chat::id, Chat::canWriteMessages)
                selection = confirmed.selection
                confirmed.recipient?.id?.let(latestConfirm)
            }, enabled = canConfirm && current.recipient != null)
        }
    }
}

@Composable
internal fun DeleteMessagesPanel(count: Int, forEveryone: Boolean, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    ActionPanel(if (count == 1) "Удалить сообщение?" else "Удалить сообщения ($count)?", onDismiss) {
        MenuRow("Удалить у себя", { onConfirm(false) }, icon = Symbol.Delete, destructive = true)
        if (forEveryone) MenuRow("Удалить у всех", { onConfirm(true) }, icon = Symbol.Delete, destructive = true)
        MenuRow("Отмена", onDismiss)
    }
}

internal enum class MessageComposerKind(val icon: Symbol, val cancelLabel: String) {
    Reply(Symbol.Reply, "Отменить ответ"),
    Edit(Symbol.Edit, "Отменить редактирование")
}

@Composable
internal fun MessageComposerMode(
    kind: MessageComposerKind,
    title: String,
    preview: String,
    onCancel: () -> Unit,
    onJump: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().background(Palette.panel).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LineIcon(kind.icon, 18.dp, Palette.muted)
        Spacer(Modifier.width(Metrics.inset))
        val jumpAction = if (onJump != null) Modifier.heightIn(min = 48.dp).clickable(
            role = Role.Button,
            onClickLabel = "Перейти к исходному сообщению",
            onClick = onJump
        ) else Modifier
        Column(Modifier.weight(1f).then(jumpAction).padding(vertical = 8.dp)) {
            BasicText(title, style = uiStyle(color = Palette.ink, fontSize = 13.sp))
            BasicText(preview, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = uiStyle(color = Palette.muted, fontSize = 13.sp))
        }
        IconControl(Symbol.Close, kind.cancelLabel, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = onCancel)
    }
}

internal fun shareMessageText(context: android.content.Context, text: String) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_TEXT, text)
    }
    try {
        context.startActivity(android.content.Intent.createChooser(send, "Поделиться сообщением"))
    } catch (_: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(context,"Нет приложений для отправки",android.widget.Toast.LENGTH_SHORT).show()
    }
}
