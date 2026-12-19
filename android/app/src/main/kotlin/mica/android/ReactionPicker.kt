package mica.android

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException
import mica.network.*

private val quick = listOf("👍", "❤️", "😂", "🔥", "👏", "😢", "😍", "🤔", "👎", "🎉", "😱", "🙏", "😁", "💯", "🤝", "🤣", "😡", "🥰", "😎", "😮", "🤯", "💔", "🤗", "👌")
private const val pendingReactionLabel = "Реакция отправляется…"

@Composable
internal fun FeatureButton(label: String, active: Boolean = false, hint: String = label, enabled: Boolean = true, click: () -> Unit) {
    Control(hint, click, Modifier.semantics { selected = active }, enabled = enabled, selected = active, framed = true, shape = Metrics.pill) {
        BasicText(label, Modifier.padding(horizontal = Metrics.gap),
            style = Type.label.copy(color = if (enabled) Palette.ink else Palette.disabled,
                fontSize = if (label.length <= 3) 17.sp else 13.sp), maxLines = 1)
    }
}

@Composable
internal fun ReactionPendingHint() {
    BasicText(pendingReactionLabel, Modifier.padding(top = 4.dp), style = Type.secondary)
}

@Composable
internal fun ReactionPicker(mine: String?, enabled: Boolean, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val choices = remember(mine) { (listOfNotNull(mine) + quick).distinct() }
    Column(Modifier.fillMaxWidth().heightIn(max = 164.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val rows = if (expanded) choices.chunked(5) else listOf(choices.take(4))
        rows.forEachIndexed { index, group ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                group.forEach { emoji ->
                    FeatureButton(emoji, mine == emoji, if (mine == emoji) "Убрать $emoji" else "Реакция $emoji", enabled) {
                        choose(emoji)
                    }
                }
                if (index == 0 && !expanded) FeatureButton("＋", hint = "Все реакции") { expanded = true }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReactionBar(summary: ReactionSummary, pending: Boolean, react: ((String) -> Unit)?, details: () -> Unit) {
    if (pending) ReactionPendingHint()
    if (summary.counts.isEmpty()) return
    val latestDetails by rememberUpdatedState(details)
    Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        summary.counts.forEach { (emoji, count) ->
            val mine = summary.mine == emoji
            // While the explicit reaction is in flight, a chip has no toggle action.
            // Keep deliberate long-press details without turning a short tap into a different action.
            val actions = if (pending) Modifier
                .pointerInput(emoji) { detectTapGestures(onLongPress = { latestDetails() }) }
                .semantics {
                    stateDescription = pendingReactionLabel
                    onLongClick("Кто отреагировал") { latestDetails(); true }
                }
            else Modifier.combinedClickable(onClick = { if (react != null) react(emoji) else details() },
                onLongClickLabel = "Кто отреагировал", onLongClick = details)
            BasicText("$emoji $count", Modifier.clip(Metrics.pill)
                .background(if (mine) Palette.hover else Palette.canvas)
                .border(Metrics.hairline, if (mine) Palette.muted else Palette.line, Metrics.pill)
                .semantics { selected = mine }
                .then(actions)
                .padding(horizontal = 10.dp, vertical = 7.dp),
                style = uiStyle(color = Palette.ink, fontSize = 14.sp))
        }
    }
}

@Composable
internal fun ReactionDetails(catalog: MessageCatalog, chat: Chat, message: ConversationMessage, dismiss: () -> Unit) {
    var users by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val profiles by catalog.people.entries.collectAsState()
    LaunchedEffect(chat.id, message.id) {
        try {
            val result = catalog.details(chat, message)
            users = result
            catalog.people.resolve(result.map { it.first })
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    ActionPanel("Реакции", dismiss) {
            val list = users
            when {
                failed -> BasicText("Не удалось получить список.", style = uiStyle(color = Palette.muted))
                list == null -> MicaLoadingIndicator(diameter = 24.dp)
                list.isEmpty() -> BasicText("Нет доступных данных", style = uiStyle(color = Palette.muted))
                else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(list) { (id, emoji) ->
                        val who = when {
                            message.outgoing && message.senderId == id -> "Вы"
                            !message.outgoing && message.senderId == id && chat.kind == ChatKind.DIALOG -> chat.title
                            else -> chat.members[id]?.takeIf(String::isNotBlank) ?: profiles[id]?.name ?: "ID $id"
                        }
                        BasicText("$emoji   $who", Modifier.padding(8.dp), style = uiStyle(color = Palette.ink, fontSize = 16.sp))
                    }
                }
            }
    }
}
