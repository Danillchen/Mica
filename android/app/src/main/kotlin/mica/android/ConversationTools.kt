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



@Composable
internal fun ToolDialog(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(panel).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(title, Modifier.weight(1f), style = TextStyle(fontSize = 18.sp, color = white))
                FeatureButton("×", hint = "Закрыть окно", click = close)
            }
            content()
        }
    }
}

@Composable
internal fun ToolInput(text: String, hint: String, max: Int, update: (String) -> Unit) {
    BasicTextField(text, { if (it.length <= max) update(it) }, singleLine = true,
        textStyle = TextStyle(color = white, fontSize = 16.sp), cursorBrush = SolidColor(gold),
        modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .22f), RoundedCornerShape(12.dp))
            .semantics { contentDescription = hint }.padding(12.dp),
        decorationBox = { field -> Box {
            if (text.isEmpty()) BasicText(hint, style = TextStyle(color = muted, fontSize = 15.sp))
            field()
        } })
}

@Composable
internal fun MessageLookup(state: ConversationState, catalog: MessageCatalog, delayed: Boolean,
                           pinnedId: String?, jump: (String) -> Unit, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<MessageHit>?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val normal = !delayed && pinnedId == null
    val local = remember(query, state.messages) {
        if (!normal || query.isBlank()) emptyList() else state.messages.asReversed()
            .filter { !it.removed && it.text?.contains(query.trim(), ignoreCase = true) == true }
            .map { MessageHit(it.id, it.text.orEmpty(), it.time, it.extras) }
    }
    LaunchedEffect(query, attempt) {
        hits = null
        loading = false
        failed = false
        if (normal && attempt == 0) return@LaunchedEffect
        loading = true
        try { hits = catalog.search(state.chat, query.takeIf { normal }, pinnedId) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    ToolDialog(if (delayed) "Отложенные" else if (normal) "Поиск сообщений" else "Закреплённое сообщение", close) {
        if (normal) {
            ToolInput(query, "Поиск в переписке", 256) { query = it; attempt = 0 }
            MessageActionText("Искать во всей истории", { attempt++ }, enabled = !loading && query.isNotBlank())
        }
        if (loading) MicaLoadingIndicator(diameter = 22.dp)
        if (failed) MessageActionText("Не удалось загрузить · Повторить", { attempt++ })
        val list = (local + hits.orEmpty()).distinctBy { it.id }
        if (list.isEmpty() && !loading && !failed && (query.isNotBlank() || !normal))
            BasicText(if (delayed) "Нет отложенных сообщений" else "Ничего не найдено", style = TextStyle(color = muted))
        LazyColumn(Modifier.heightIn(max = 420.dp).weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(list, key = { it.id }) { hit ->
                Column(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .16f), RoundedCornerShape(12.dp)).padding(10.dp)) {
                    hit.time?.let {
                        BasicText(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it)),
                            style = TextStyle(color = muted, fontSize = 12.sp))
                    }
                    RichMessage(hit.text, hit.extras.marks, true)
                    Row {
                        if (!delayed && state.messages.any { it.id == hit.id }) MessageActionText("Перейти", { close(); jump(hit.id) })
                        MessageActionText("Копировать", {
                            context.getSystemService(android.content.ClipboardManager::class.java)
                                ?.setPrimaryClip(android.content.ClipData.newPlainText("Сообщение", hit.text))
                        })
                    }
                }
            }
        }
    }
}

@Composable
internal fun DeliveryDialog(send: (Delivery) -> Unit, close: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var whenAt by remember { mutableStateOf<Long?>(null) }
    var silent by remember { mutableStateOf(false) }
    ToolDialog("Отправка", close) {
        FeatureButton(if (silent) "✓ Без звука" else "Без звука", silent) { silent = !silent }
        MessageActionText("Выбрать дату и время", {
            val c = java.util.Calendar.getInstance().apply { add(java.util.Calendar.MINUTE, 10) }
            android.app.DatePickerDialog(context, { _, y, m, d ->
                android.app.TimePickerDialog(context, { _, h, min ->
                    c.set(y, m, d, h, min, 0)
                    c.set(java.util.Calendar.MILLISECOND, 0)
                    whenAt = c.timeInMillis
                }, c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), true).show()
            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH))
                .apply { datePicker.minDate = System.currentTimeMillis() }.show()
        })
        whenAt?.let { time ->
            BasicText(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm z", java.util.Locale.getDefault()).format(java.util.Date(time)),
                style = TextStyle(color = white, fontSize = 16.sp))
            if (time <= System.currentTimeMillis()) BasicText("Укажите время в будущем.", style = TextStyle(color = gold))
        }
        MessageActionText(if (whenAt == null) "Отправить сейчас" else "Запланировать", {
            close()
            send(Delivery(!silent, whenAt))
        }, enabled = whenAt?.let { it > System.currentTimeMillis() } ?: true)
    }
}

@Composable
internal fun MentionSuggestions(members: Map<String, String>, catalog: MessageCatalog, query: String,
                                choose: (String, String) -> Unit) {
    var names by remember(members) { mutableStateOf(members) }
    LaunchedEffect(members) {
        try { names = members + catalog.names(members.filterValues { it.isBlank() }.keys.toList()) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep the IDs that were already available in this chat. */ }
    }
    val results = names.filter { (id, name) -> id.startsWith(query) || name.contains(query, true) }
    LazyRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        items(results.keys.toList()) { id ->
            val title = results[id].orEmpty().ifBlank { "ID $id" }
            FeatureButton("@$title") { choose(id, title) }
        }
    }
}
