package mica.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import mica.network.*

@Composable
internal fun StickerImage(sticker: Sticker, modifier: Modifier) {
    val url = sticker.url
    var bitmap by remember(url) { mutableStateOf(url?.let(AttachmentImageLoader::cached)) }
    var loading by remember(url) { mutableStateOf(bitmap == null && url != null) }
    if (url != null && bitmap == null && loading) LaunchedEffect(url) {
        bitmap = AttachmentImageLoader.load(url)
        loading = false
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val image = bitmap
        when {
            image != null -> Image(image.asImageBitmap(), contentDescription = "Стикер", modifier = Modifier.fillMaxSize())
            loading -> MicaLoadingIndicator(diameter = 24.dp)
            else -> BasicText(sticker.tags.firstOrNull() ?: "Стикер #${sticker.id}",
                style = uiStyle(color = Palette.muted, fontSize = 13.sp), maxLines = 2)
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
    insert: (String) -> ComposerEmojiInsertion,
    send: (Sticker) -> Unit,
    dismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val navigation = remember(initialPack) { StickerPickerNavigation(initialPack) }
    var changing by remember { mutableStateOf(false) }
    var favoriteError by remember { mutableStateOf(false) }
    var emoji by remember { mutableStateOf(initialPack == null) }
    var emojiFeedback by remember { mutableStateOf<String?>(null) }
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
    val tagQuery = remember(query) { StickerTagQuery(query) }

    // Keep browse scroll state while its subtree is replaced by the shorter preview.
    // Only the sticker grid and its outer scroll belong to a particular pack/filter.
    val emojiGrid = rememberLazyGridState()
    val emojiScroll = rememberScrollState()
    val packStrip = rememberLazyListState()
    val (stickerGrid, stickerScroll) = key(selected?.id, tagQuery.viewportKey) {
        rememberLazyGridState() to rememberScrollState()
    }
    val previewScroll = key(preview?.id) { rememberScrollState() }
    val panelScroll = when {
        preview != null -> previewScroll
        emoji -> emojiScroll
        else -> stickerScroll
    }
    LaunchedEffect(emojiFeedback, emoji) {
        // On short screens, reveal feedback without disturbing the emoji grid's own position.
        if (emoji && emojiFeedback != null) emojiScroll.scrollTo(0)
    }

    LaunchedEffect(emoji, page, retry) {
        if (emoji) return@LaunchedEffect
        val requestRevision = navigation.revision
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
            if (page == 0 && selected == null && requestRevision == navigation.revision) {
                val available = packs
                val packIds = available.map { it.id }
                val directPack = navigation.directPackLoaded(requestRevision, packIds)
                if (directPack != null) {
                    // This entry has already resolved. Loading the unrelated recent grid cannot help it.
                    stickers = emptyList()
                    selected = available.first { it.id == directPack }
                } else {
                    val serverRecent = catalog.stickers(data.recent.take(80))
                    val combined = (recent + serverRecent).distinctBy { it.id }
                    val choice = navigation.recentLoaded(requestRevision, packIds, combined.isNotEmpty())
                    if (choice != null) {
                        selected = available.find { it.id == choice.packId }
                        stickers = if (selected == null) combined else emptyList()
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    var packLoading by remember { mutableStateOf(false) }
    LaunchedEffect(selected, chunk, retry, emoji) {
        val pack = selected ?: return@LaunchedEffect
        if (emoji) return@LaunchedEffect
        val requestRevision = navigation.revision
        packLoading = true
        failed = false
        if (chunk == 0) stickers = emptyList()
        try {
            val result = catalog.stickers(pack.ids.drop(chunk * 100).take(100))
            if (requestRevision == navigation.revision && selected?.id == pack.id) {
                stickers = (stickers + result).distinctBy { it.id }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { packLoading = false }
    }
    androidx.activity.compose.BackHandler {
        when (stickerPickerBack(preview != null, emoji, query.isNotEmpty())) {
            StickerPickerBack.ClosePreview -> preview = null
            StickerPickerBack.ClearQuery -> query = ""
            StickerPickerBack.Dismiss -> dismiss()
        }
    }
    val limit = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp * .53f
    DividerLine()
    Column(Modifier.fillMaxWidth().heightIn(max = limit).background(Palette.panel)
        .verticalScroll(panelScroll).padding(Metrics.gap).semantics { paneTitle = "Эмодзи и стикеры" },
        verticalArrangement = Arrangement.spacedBy(Metrics.gap)) {
        val current = preview
        if (current != null) {
            StickerImage(current, Modifier.size(150.dp).align(Alignment.CenterHorizontally))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                MessageActionText("Назад", { preview = null })
                MessageActionText("Отправить стикер", { send(current) }, enabled = sendEnabled)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                FeatureButton("Эмодзи", emoji) { emoji = true }
                FeatureButton("Стикеры", !emoji) { emoji = false }
                Spacer(Modifier.weight(1f))
                IconControl(Symbol.Close, "Закрыть панель", onClick = dismiss)
            }
            if (emoji) {
                emojiFeedback?.let { feedback ->
                    BasicText(feedback, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                        style = uiStyle(color = Palette.danger, fontSize = 13.sp))
                }
                LazyVerticalGrid(GridCells.Adaptive(44.dp), Modifier.heightIn(max = 320.dp), state = emojiGrid) {
                    items(emojiGroups) { item ->
                        Box(Modifier.size(46.dp).clickable(role = Role.Button) {
                            emojiFeedback = when (insert(item)) {
                                is ComposerEmojiInsertion.Applied -> null
                                ComposerEmojiInsertion.TooLong -> "В черновике не осталось места для этого эмодзи. Сократите текст или выделите фрагмент для замены."
                                ComposerEmojiInsertion.DraftUnavailable -> "Эмодзи не вставлен. Проверьте черновик и положение курсора."
                            }
                        }, contentAlignment = Alignment.Center) {
                            BasicText(item, style = uiStyle(fontSize = 23.sp))
                        }
                    }
                }
            } else {
                LazyRow(state = packStrip, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    item {
                        FeatureButton("Недавние", selected == null) {
                            navigation.explicitChoice()
                            selected = null
                            page = 0
                            chunk = 0
                            query = ""
                            stickers = recent
                            retry++
                        }
                    }
                    items(packs, key = { it.id }) { pack ->
                        FeatureButton(pack.name, selected?.id == pack.id) {
                            if (selected?.id != pack.id) {
                                navigation.explicitChoice()
                                selected = pack
                                stickers = emptyList()
                                chunk = 0
                                query = ""
                            }
                        }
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
                    if (favoriteError) BasicText("Не удалось изменить избранное", style = uiStyle(color = Palette.muted))
                }
                SearchField(query, "Поиск по тегам стикеров") { query = limitStickerQuery(it) }
                if (failed) MessageActionText("Ошибка загрузки · Повторить", { retry++ })
                if (loading || packLoading) MicaLoadingIndicator(diameter = 24.dp)
                val visible = remember(stickers, tagQuery) {
                    if (tagQuery.isActive) stickers.filter { tagQuery.matches(it.tags) } else stickers
                }
                val hasMoreStickers = (selected?.ids?.size ?: 0) > (chunk + 1) * 100
                if (!failed && !loading && !packLoading && visible.isEmpty()) {
                    val emptyMessage = when {
                        !tagQuery.isActive -> "Пока нет стикеров"
                        hasMoreStickers -> "В загруженных стикерах совпадений нет"
                        else -> "Стикеры не найдены"
                    }
                    BasicText(emptyMessage, style = uiStyle(color = Palette.muted))
                }
                LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.heightIn(max = 260.dp), state = stickerGrid) {
                    items(visible, key = { it.id }) { sticker ->
                        StickerImage(sticker, Modifier.aspectRatio(1f).clip(Metrics.shape)
                            .clickable { preview = sticker }.padding(4.dp))
                    }
                }
                if (hasMoreStickers)
                    MessageActionText("Ещё стикеры", { chunk++ }, enabled = !packLoading)
            }
        }
    }
}
