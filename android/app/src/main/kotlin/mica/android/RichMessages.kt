package mica.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.URLSpan
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import mica.network.*

private val formatNames = linkedMapOf("MONOSPACED" to "Код", "STRONG" to "Жирный",
    "EMPHASIZED" to "Курсив", "UNDERLINE" to "Подчёркнутый", "STRIKETHROUGH" to "Зачёркнутый",
    "QUOTE" to "Цитата", "HEADING" to "Заголовок", "LINK" to "Ссылка")

/** Full-message copy only. The native selection clipboard behavior is separate. */
internal fun copyFullMessageText(context: Context, messages: List<ConversationMessage>) {
    val text = fullMessageClipboard(messages.mapNotNull { message ->
        message.text?.takeUnless { message.removed }?.let { value ->
            val links = message.extras.marks.mapNotNull { mark ->
                if (mark.type == "LINK" && MessageFeatures.valid(value, mark)) {
                    mark.url?.let { FullMessageClipboardLink(mark.from, mark.end, it) }
                } else null
            }
            FullMessageClipboardSource(value, links)
        }
    }, MessageFeatures::webLink) ?: return
    val clip = text.htmlText?.let { html ->
        // Android styled paste can use these original characters instead of reparsing HTML whitespace.
        val styled = SpannableString(text.plainText)
        text.links.forEach { link ->
            styled.setSpan(URLSpan(link.url), link.from, link.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        ClipData.newHtmlText("Сообщение", styled, html)
    }
        ?: ClipData.newPlainText("Сообщение", text.plainText)
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}

internal fun styledMessage(text: String, marks: List<TextMark>): AnnotatedString = buildAnnotatedString {
    append(text)
    for (m in marks) {
        if (!MessageFeatures.valid(text, m)) continue
        val style = when (m.type) {
            "STRONG" -> SpanStyle(fontWeight = FontWeight.Bold)
            "EMPHASIZED" -> SpanStyle(fontStyle = FontStyle.Italic)
            "UNDERLINE" -> SpanStyle(textDecoration = TextDecoration.Underline)
            "STRIKETHROUGH" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            "MONOSPACED" -> SpanStyle(fontFamily = Type.mono, background = Palette.canvas, color = Palette.ink)
            "QUOTE" -> SpanStyle(color = Palette.ink, background = Palette.hover, fontStyle = FontStyle.Italic)
            "HEADING" -> SpanStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp)
            "USER_MENTION", "LINK" -> SpanStyle(color = Palette.ink, textDecoration = TextDecoration.Underline)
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
    if (marks.isEmpty() && !text.contains("http", ignoreCase = true)) {
        BasicText(text, style = Type.body)
        return
    }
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
    BasicText(styled, style = Type.body)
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
            Column(Modifier.clip(Metrics.shape).background(Palette.panel).padding(16.dp)) {
                BasicText("Открыть ссылку?", style = uiStyle(color = Palette.ink, fontSize = 16.sp))
                BasicText(url, Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                    style = uiStyle(color = Palette.muted))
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
            val result = marks.flatMap { mark ->
                composerStyleSpansAfterClear(mark.type, mark.from, mark.end, selection.start, selection.end).map { span ->
                    if (span.start == mark.from && span.end == mark.end) mark
                    else mark.copy(from = span.start, length = span.end - span.start)
                }
            }
            change(result)
        }
    }
    if (editingLink) Dialog(onDismissRequest = { editingLink = false }) {
        Column(Modifier.fillMaxWidth().clip(Metrics.shape).background(Palette.panel).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            BasicText("Адрес ссылки", style = uiStyle(color = Palette.ink, fontSize = 16.sp))
            BasicTextField(url, { if (it.length <= 2048) url = it }, singleLine = true,
                textStyle = uiStyle(color = Palette.ink, fontSize = 16.sp), cursorBrush = SolidColor(Palette.ink),
                modifier = Modifier.fillMaxWidth().background(Palette.control).padding(12.dp))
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
