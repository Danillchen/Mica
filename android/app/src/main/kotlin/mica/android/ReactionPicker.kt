package mica.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import mica.network.*

private val gold = Color(0xFFF1C67B)
private val white = Color(0xFFF3EFEB)
private val muted = Color(0xFFC7BDB4)
private val panel = Color(0xFF211F1D)

private val quick = listOf("👍", "❤️", "😂", "🔥", "👏", "😢", "😍", "🤔", "👎", "🎉", "😱", "🙏", "😁", "💯", "🤝", "🤣", "😡", "🥰", "😎", "😮", "🤯", "💔", "🤗", "👌")

@Composable
internal fun FeatureButton(label: String, active: Boolean = false, hint: String = label, click: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(16.dp))
        .background(if (active) gold.copy(alpha = .19f) else Color.White.copy(alpha = .045f))
        .semantics { contentDescription = hint; selected = active }
        .clickable(role = Role.Button, onClick = click)
        .defaultMinSize(42.dp, 42.dp).padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center) {
        BasicText(label, style = TextStyle(color = if (active) gold else white, fontSize = 15.sp), maxLines = 1)
    }
}

@Composable
internal fun ReactionPicker(mine: String?, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val choices = (listOfNotNull(mine) + quick).distinct()
    Column(Modifier.fillMaxWidth().heightIn(max = 164.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val rows = if (expanded) choices.chunked(5) else listOf(choices.take(4))
        rows.forEachIndexed { index, group ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                group.forEach { emoji ->
                    FeatureButton(emoji, mine == emoji, if (mine == emoji) "Убрать $emoji" else "Реакция $emoji") { choose(emoji) }
                }
                if (index == 0 && !expanded) FeatureButton("＋", hint = "Все реакции") { expanded = true }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReactionBar(summary: ReactionSummary, react: ((String) -> Unit)?, details: () -> Unit) {
    if (summary.counts.isEmpty()) return
    Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        summary.counts.forEach { (emoji, count) ->
            val mine = summary.mine == emoji
            BasicText("$emoji $count", Modifier.clip(RoundedCornerShape(18.dp))
                .background(if (mine) gold.copy(alpha = .23f) else Color.White.copy(alpha = .08f))
                .semantics { selected = mine }
                .combinedClickable(onClick = { if (react != null) react(emoji) else details() },
                    onLongClickLabel = "Кто отреагировал", onLongClick = details)
                .padding(horizontal = 10.dp, vertical = 7.dp),
                style = TextStyle(color = if (mine) gold else white, fontSize = 14.sp))
        }
    }
}

@Composable
internal fun ReactionDetails(catalog: MessageCatalog, chat: Chat, message: ConversationMessage, dismiss: () -> Unit) {
    var users by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(chat.id, message.id) {
        try { users = catalog.details(chat, message) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    Dialog(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(panel).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText("Реакции", style = TextStyle(color = white, fontSize = 20.sp))
            val list = users
            when {
                failed -> BasicText("Не удалось получить список.", style = TextStyle(color = muted))
                list == null -> MicaLoadingIndicator(diameter = 24.dp)
                list.isEmpty() -> BasicText("Нет доступных данных", style = TextStyle(color = muted))
                else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(list) { (id, emoji) ->
                        val who = when {
                            message.outgoing && message.senderId == id -> "Вы"
                            !message.outgoing && message.senderId == id && chat.kind == ChatKind.DIALOG -> chat.title
                            else -> "ID $id"
                        }
                        BasicText("$emoji   $who", Modifier.padding(8.dp), style = TextStyle(color = white, fontSize = 16.sp))
                    }
                }
            }
            FeatureButton("Закрыть", click = dismiss)
        }
    }
}
