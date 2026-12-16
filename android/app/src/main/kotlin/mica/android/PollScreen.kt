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
import kotlinx.coroutines.launch

private val gold = Color(0xFFF1C67B)
private val white = Color(0xFFF3EFEB)
private val muted = Color(0xFFC7BDB4)
private val panel = Color(0xFF211F1D)

@Composable
internal fun PollEditor(send: (mica.protocol.Value.Object) -> Unit, close: () -> Unit) {
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var question by remember { mutableStateOf("") }
    var answers by remember { mutableStateOf(listOf("", "")) }
    ToolDialog("Новый опрос", close) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ToolInput(question, "Вопрос", 255) { question = it }
            answers.forEachIndexed { i, answer ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        ToolInput(answer, "Вариант ${i + 1}", 100) { text ->
                            answers = answers.toMutableList().apply { set(i, text) }
                        }
                    }
                    if (answers.size > 2) FeatureButton("−", hint = "Удалить вариант ${i + 1}") {
                        answers = answers.filterIndexed { index, _ -> index != i }
                    }
                }
            }
            if (answers.size < 10) MessageActionText("＋ Добавить вариант", { answers = answers + "" })
            BasicText("Один вариант ответа. Голоса могут быть видны участникам.", style = TextStyle(color = muted))
            if (answers.all(String::isNotBlank) && answers.map { it.trim().lowercase() }.distinct().size != answers.size)
                BasicText("Варианты должны различаться.", style = TextStyle(color = gold))
        }
        val valid = question.isNotBlank() && answers.all(String::isNotBlank) &&
            answers.map { it.trim().lowercase() }.distinct().size == answers.size
        MessageActionText("Отправить опрос", { keyboard?.hide(); send(ChatTools.createPoll(question, answers)); close() }, enabled = valid)
    }
}

@Composable
internal fun PollCard(chat: Chat, messageId: String, initial: ChatPoll, catalog: MessageCatalog, interactive: Boolean) {
    var poll by remember(initial) { mutableStateOf(initial) }
    var selected by remember(poll) { mutableStateOf(poll.options.filter { it.mine }.map { it.id }.toSet()) }
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(initial, attempt) {
        if (attempt == 0 && initial.options.isNotEmpty()) return@LaunchedEffect
        loading = true
        try { poll = catalog.poll(chat, messageId, initial.id); failure = false }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure = true }
        finally { loading = false }
    }
    BasicText(poll.title, style = TextStyle(color = white, fontWeight = FontWeight.Bold, fontSize = 16.sp))
    BasicText("Опрос · Голосов: ${poll.total}", style = TextStyle(color = muted, fontSize = 13.sp))
    val open = interactive && !loading && !failure && (poll.settings and 8 == 0)
    poll.options.forEach { option ->
        val chosen = option.id in selected
        val share = if (poll.total > 0) (option.votes.toFloat() / poll.total).coerceIn(0f, 1f) else 0f
        Box(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = .18f)).semantics { this.selected = chosen }
            .clickable(enabled = open) {
                selected = if (chosen) selected - option.id else setOf(option.id)
            }) {
            if (share > 0f) Box(Modifier.matchParentSize()) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(share).background(gold.copy(alpha = .16f)))
            }
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(if (chosen) "●  " else "○  ", style = TextStyle(color = gold))
                BasicText(option.text, Modifier.weight(1f), style = TextStyle(color = white))
                BasicText(" ${option.votes}", style = TextStyle(color = muted))
            }
        }
    }
    if (loading) MicaLoadingIndicator(diameter = 22.dp)
    if (failure) BasicText("Не удалось подтвердить состояние опроса.", style = TextStyle(color = muted))
    val changed = selected != poll.options.filter { it.mine }.map { it.id }.toSet()
    if (open && selected.isNotEmpty() && changed) {
        BasicText("Ваш выбор может быть виден другим.", style = TextStyle(color = muted, fontSize = 12.sp))
        MessageActionText("Проголосовать", {
            loading = true
            scope.launch {
                try { poll = catalog.vote(chat, messageId, poll, selected) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failure = true }
                finally { loading = false }
            }
        })
    }
    if (interactive) MessageActionText("Обновить опрос", { attempt++ }, enabled = !loading)
}
