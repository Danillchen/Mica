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

private val formatNames = linkedMapOf("MONOSPACED" to "Код", "STRONG" to "Жирный",
    "EMPHASIZED" to "Курсив", "UNDERLINE" to "Подчёркнутый", "STRIKETHROUGH" to "Зачёркнутый",
    "QUOTE" to "Цитата", "HEADING" to "Заголовок", "LINK" to "Ссылка")

internal fun styledMessage(text: String, marks: List<TextMark>): AnnotatedString = buildAnnotatedString {
    append(text)
    for (m in marks) {
        if (!MessageFeatures.valid(text, m)) continue
        val style = when (m.type) {
            "STRONG" -> SpanStyle(fontWeight = FontWeight.Bold)
            "EMPHASIZED" -> SpanStyle(fontStyle = FontStyle.Italic)
            "UNDERLINE" -> SpanStyle(textDecoration = TextDecoration.Underline)
            "STRIKETHROUGH" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            "MONOSPACED" -> SpanStyle(fontFamily = FontFamily.Monospace, background = Color(0xFF121212), color = gold)
            "QUOTE" -> SpanStyle(color = Color(0xFFE0C99C), background = Color(0xFF38332B), fontStyle = FontStyle.Italic)
            "HEADING" -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp)
            "USER_MENTION", "LINK" -> SpanStyle(color = gold, textDecoration = TextDecoration.Underline)
            else -> continue
        }
        addStyle(style, m.from, m.end)
    }
}

internal fun codeFragments(text: String, marks: List<TextMark>) = marks
    .filter { it.type == "MONOSPACED" && MessageFeatures.valid(text, it) }
    .sortedBy { it.from }.map { text.substring(it.from, it.end) }

private val urlPattern = Regex("""https?://[^\s<>"']{1,2048}""", RegexOption.IGNORE_CASE)
internal fun autoLinks(text: String, marks: List<TextMark>): List<TextMark> =
    urlPattern.findAll(text).mapNotNull { match ->
        val url = match.value.trimEnd('.', ',', ':', ';', '!', '?', ')', ']')
        val start = match.range.first
        if (marks.any { it.type in setOf("MONOSPACED", "LINK") && it.from <= match.range.last && it.end > start } ||
            !MessageFeatures.webLink(url)) null else TextMark("LINK", start, url.length, url)
    }.take(12).toList()

@Composable
internal fun RichMessage(text: String, marks: List<TextMark>, interactive: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var target by remember(text) { mutableStateOf<String?>(null) }
    val all = remember(text, marks) { marks + autoLinks(text, marks) }
    val styled = remember(text, all, interactive) {
        buildAnnotatedString {
            append(styledMessage(text, all))
            if (interactive) for (m in all) {
                val url = m.url ?: continue
                if (m.type == "LINK" && MessageFeatures.valid(text, m)) {
                    addLink(LinkAnnotation.Clickable(url, linkInteractionListener = { target = url }), m.from, m.end)
                }
            }
        }
    }
    BasicText(styled, style = TextStyle(color = white, fontSize = 16.sp, lineHeight = 22.sp))
    if (interactive) {
        val fragments = remember(text, marks) { codeFragments(text, marks) }
        if (fragments.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState())) {
            fragments.forEachIndexed { i, code ->
                MessageActionText(if (fragments.size == 1) "Копировать код" else "Копировать код ${i + 1}", {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("Код", code))
                    if (android.os.Build.VERSION.SDK_INT < 33) android.widget.Toast.makeText(
                        context, "Код скопирован", android.widget.Toast.LENGTH_SHORT).show()
                })
            }
        }
    }
    target?.let { url ->
        val handler = androidx.compose.ui.platform.LocalUriHandler.current
        Dialog(onDismissRequest = { target = null }) {
            Column(Modifier.clip(RoundedCornerShape(18.dp)).background(panel).padding(16.dp)) {
                BasicText("Открыть ссылку?", style = TextStyle(color = white, fontSize = 18.sp))
                BasicText(url, Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    style = TextStyle(color = muted))
                Row {
                    MessageActionText("Отмена", { target = null })
                    MessageActionText("Открыть", {
                        target = null
                        runCatching { handler.openUri(url) }.onFailure {
                            android.widget.Toast.makeText(context, "Ссылка недоступна", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    })
                }
            }
        }
    }
}

@Composable
internal fun FormatBar(value: TextFieldValue, marks: List<TextMark>, change: (List<TextMark>) -> Unit) {
    val selection = value.selection
    if (selection.collapsed) return
    val start = selection.min
    val length = selection.max - start
    var editingLink by remember(selection) { mutableStateOf(false) }
    var url by remember(selection) { mutableStateOf("https://") }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((type, label) in formatNames) {
            val applied = marks.firstOrNull { it.type == type && it.from <= start && it.end >= selection.max }
            FeatureButton(label, applied != null) {
                if (type == "LINK" && applied == null) editingLink = true
                else change(toggleMark(marks, TextMark(type, start, length, applied?.url)))
            }
        }
        FeatureButton("Снять стили") {
            val result = marks.flatMap { m ->
                if (m.end <= start || m.from >= selection.max) listOf(m) else listOfNotNull(
                    m.copy(length = start - m.from).takeIf { it.length > 0 },
                    m.copy(from = selection.max, length = m.end - selection.max).takeIf { it.length > 0 })
            }
            change(result)
        }
    }
    if (editingLink) Dialog(onDismissRequest = { editingLink = false }) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(panel).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BasicText("Адрес ссылки", style = TextStyle(color = white, fontSize = 18.sp))
            BasicTextField(url, { if (it.length <= 2048) url = it }, singleLine = true,
                textStyle = TextStyle(color = white, fontSize = 16.sp), cursorBrush = SolidColor(gold),
                modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .25f)).padding(12.dp))
            Row {
                MessageActionText("Отмена", { editingLink = false })
                MessageActionText("Применить", {
                    change(toggleMark(marks, TextMark("LINK", start, length, url.trim())))
                    editingLink = false
                }, enabled = MessageFeatures.webLink(url.trim()))
            }
        }
    }
}
