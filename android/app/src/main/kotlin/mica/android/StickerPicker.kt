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
import kotlinx.coroutines.launch
import mica.network.*

private val gold = Color(0xFFF1C67B)
private val white = Color(0xFFF3EFEB)
private val muted = Color(0xFFC7BDB4)
private val panel = Color(0xFF211F1D)

@Composable
internal fun StickerImage(sticker: Sticker, modifier: Modifier) {
    val url = sticker.url
    var bitmap by remember(url) { mutableStateOf(url?.let(AttachmentImageLoader::cached)) }
    var loading by remember(url) { mutableStateOf(bitmap == null && url != null) }
    LaunchedEffect(url) {
        if (url != null && bitmap == null) bitmap = AttachmentImageLoader.load(url)
        loading = false
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val image = bitmap
        when {
            image != null -> Image(image.asImageBitmap(), contentDescription = "Стикер", modifier = Modifier.fillMaxSize())
            loading -> MicaLoadingIndicator(diameter = 24.dp)
            else -> BasicText(sticker.tags.firstOrNull() ?: "Стикер #${sticker.id}",
                style = TextStyle(color = muted, fontSize = 13.sp), maxLines = 2)
        }
    }
}

private val emojiGroups = listOf(
    "😀 😃 😄 😁 😆 😅 😂 🤣 🥹 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😗 😋 😛 😜 🤪 😝 🤑 🤗 🤭 🫢 🫣 🤫 🤔 🫡 🤐 🤨 😐 😑 😶 😏 😒 🙄 😬 😮‍💨 🤥 😔 😪 🤤 😴 😷 🤒 🤕 🤢 🤮 🤧 🥵 🥶 🥴 😵 🤯 🤠 🥳 🥸 😎 🤓 🧐 😕 😟 🙁 ☹️ 😮 😯 😲 😳 🥺 😦 😧 😨 😰 😥 😢 😭 😱 😖 😣 😞 😓 😩 😫 🥱 😤 😡 🤬 😈 👿 💀 💩 🤡 👻 👽 🤖 😺 😹 😻 🙈 🙉 🙊",
    "❤️ 🧡 💛 💚 💙 💜 🖤 🤍 🤎 💔 ❤️‍🔥 💗 💖 💕 💞 💯 💢 💥 💫 💦 💨 💭 💤 👋 🤚 🖐️ ✋ 👌 🤌 ✌️ 🤞 🫶 🤟 🤘 🤙 👈 👉 👆 👇 👍 👎 ✊ 👊 👏 🙌 🤝 🙏 💪 👀 🧠",
    "🐶 🐱 🐭 🐹 🐰 🦊 🐻 🐼 🐨 🐯 🦁 🐮 🐷 🐸 🐵 🐧 🦄 🐝 🦋 🌸 🌹 🌻 🌲 🍀 🍁 🌎 🌙 ⭐ ☀️ 🌈 ⚡ 🔥 ❄️ 🌊 🍎 🍓 🍒 🍉 🍕 🍔 🍟 🍩 🎂 ☕ 🍻 🎉 🎁 🎈 🏆 ⚽ 🎮 🎵 📷 💻 📌 ✅ ❌ ❓ ⚠️ 🚀"
).flatMap { it.split(" ") }

@Composable
internal fun StickerPicker(
    catalog: MessageCatalog,
    chat: Chat,
    recent: List<Sticker>,
    initialPack: Long?,
    sendEnabled: Boolean,
    insert: (String) -> Unit,
    send: (Sticker) -> Unit,
    dismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var changing by remember { mutableStateOf(false) }
    var favoriteError by remember { mutableStateOf(false) }
    var emoji by remember { mutableStateOf(initialPack == null) }
    var selected by remember { mutableStateOf<StickerPack?>(null) }
    var packs by remember { mutableStateOf(emptyList<StickerPack>()) }
    var index by remember { mutableStateOf<StickerIndex?>(null) }
    var stickers by remember { mutableStateOf(recent) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    var chunk by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<Sticker?>(null) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(emoji, page, retry) {
        if (emoji) return@LaunchedEffect
        loading = true
        failed = false
        try {
            var data = index ?: try { catalog.index() } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (initialPack == null) throw e
                StickerIndex(listOf(initialPack), emptyList(), null)
            }
            if (initialPack != null) data = data.copy(sets = (listOf(initialPack) + data.sets).distinct())
            if (data.sets.size <= page * 40 && data.marker != null) {
                val more = catalog.page(requireNotNull(data.marker))
                data = data.copy(sets = (data.sets + more.sets).distinct(), marker = more.marker?.takeUnless { it == data.marker })
            }
            index = data
            val loaded = catalog.packs(data.sets.drop(page * 40).take(40))
            packs = (packs + loaded).distinctBy { it.id }
            if (page == 0 && selected == null) {
                val serverRecent = catalog.stickers(data.recent.take(80))
                stickers = (recent + serverRecent).distinctBy { it.id }
                selected = packs.find { it.id == initialPack } ?: packs.firstOrNull().takeIf { stickers.isEmpty() && retry == 0 }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    var packLoading by remember { mutableStateOf(false) }
    LaunchedEffect(selected, chunk, retry, emoji) {
        val pack = selected ?: return@LaunchedEffect
        if (emoji) return@LaunchedEffect
        packLoading = true
        failed = false
        if (chunk == 0) stickers = emptyList()
        try {
            val result = catalog.stickers(pack.ids.drop(chunk * 100).take(100))
            stickers = (stickers + result).distinctBy { it.id }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { packLoading = false }
    }
    Dialog(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(panel).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                FeatureButton("Эмодзи", emoji) { emoji = true }
                FeatureButton("Стикеры", !emoji) { emoji = false }
                Spacer(Modifier.weight(1f))
                FeatureButton("×", hint = "Закрыть панель") { dismiss() }
            }
            if (emoji) {
                LazyVerticalGrid(GridCells.Adaptive(44.dp), Modifier.heightIn(max = 320.dp)) {
                    items(emojiGroups) { item ->
                        Box(Modifier.size(46.dp).clickable { insert(item) }, contentAlignment = Alignment.Center) {
                            BasicText(item, style = TextStyle(fontSize = 25.sp))
                        }
                    }
                }
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    item {
                        FeatureButton("Недавние", selected == null) {
                            selected = null
                            page = 0
                            chunk = 0
                            stickers = recent
                            retry++
                        }
                    }
                    items(packs, key = { it.id }) { pack ->
                        FeatureButton(pack.name, selected == pack) { selected = pack; chunk = 0; query = "" }
                    }
                    if ((index?.sets?.size ?: 0) > (page + 1) * 40 || index?.marker != null)
                        item { FeatureButton("Ещё наборы") { if (!loading) page++ } }
                }
                selected?.let { pack ->
                    val saved = index?.favorites.orEmpty()
                    val add = pack.id !in saved
                    MessageActionText(if (add) "Добавить набор в избранное" else "Убрать набор из избранного", {
                        changing = true
                        favoriteError = false
                        scope.launch {
                            try {
                                if (catalog.favorite(chat, pack.id, add)) {
                                    index = index?.copy(favorites = if (add) saved + pack.id else saved - pack.id)
                                } else favoriteError = true
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { favoriteError = true }
                            finally { changing = false }
                        }
                    }, enabled = !changing && chat.canWriteMessages())
                    if (favoriteError) BasicText("Не удалось изменить избранное", style = TextStyle(color = muted))
                }
                BasicTextField(query, { query = it.take(64) }, singleLine = true,
                    textStyle = TextStyle(color = white, fontSize = 15.sp), cursorBrush = SolidColor(gold),
                    modifier = Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .2f), RoundedCornerShape(12.dp)).padding(10.dp),
                    decorationBox = { field -> Box {
                        if (query.isEmpty()) BasicText("Поиск по тегам в наборе", style = TextStyle(color = muted))
                        field()
                    } })
                if (failed) MessageActionText("Ошибка загрузки · Повторить", { retry++ })
                if (loading || packLoading) MicaLoadingIndicator(diameter = 24.dp)
                val visible = stickers.filter { s -> query.isBlank() || s.tags.any { it.contains(query.trim(), true) } }
                if (!failed && !loading && !packLoading && visible.isEmpty()) {
                    BasicText(if (query.isNotBlank()) "Стикеры не найдены" else "Пока нет стикеров",
                        style = TextStyle(color = muted))
                }
                LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.heightIn(max = 260.dp)) {
                    items(visible, key = { it.id }) { sticker ->
                        StickerImage(sticker, Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                            .clickable { preview = sticker }.padding(4.dp))
                    }
                }
                if ((selected?.ids?.size ?: 0) > (chunk + 1) * 100)
                    MessageActionText("Ещё стикеры", { chunk++ }, enabled = !packLoading)
            }
        }
    }
    preview?.let { sticker ->
        Dialog(onDismissRequest = { preview = null }) {
            Column(Modifier.clip(RoundedCornerShape(20.dp)).background(panel).padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                StickerImage(sticker, Modifier.size(180.dp))
                Row {
                    MessageActionText("Назад", { preview = null })
                    MessageActionText("Отправить стикер", { send(sticker) }, enabled = sendEnabled)
                }
            }
        }
    }
}
