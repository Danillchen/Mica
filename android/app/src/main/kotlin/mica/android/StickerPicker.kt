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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

private enum class PickerLoad { Idle, Loading, Ready, Failed }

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
    var emojiFeedbackRevision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<StickerPack?>(null) }
    var packs by remember { mutableStateOf(emptyList<StickerPack>()) }
    var index by remember { mutableStateOf<StickerIndex?>(null) }
    var packStickers by remember { mutableStateOf(emptyList<Sticker>()) }
    var serverRecent by remember { mutableStateOf(emptyList<Sticker>()) }
    var catalogLoad by remember { mutableStateOf(PickerLoad.Idle) }
    var packLoad by remember { mutableStateOf(PickerLoad.Idle) }
    var recentLoad by remember { mutableStateOf(PickerLoad.Idle) }
    var incompleteCatalog by remember { mutableStateOf(false) }
    var missingDirectPack by remember { mutableStateOf(false) }
    var incompletePack by remember { mutableStateOf(false) }
    var incompleteRecent by remember { mutableStateOf(false) }
    var stickerJob by remember { mutableStateOf<Job?>(null) }
    var packOpening by remember { mutableIntStateOf(0) }
    val stickerLane = remember { Mutex() }
    val packPages = remember { StickerPageCursor(40) }
    val stickerPages = remember { StickerPageCursor(100) }
    val markers = remember { StickerPackMarkers() }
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
    LaunchedEffect(emojiFeedbackRevision, emoji) {
        // On short screens, reveal feedback without disturbing the emoji grid's own position.
        if (emoji && emojiFeedback != null) emojiScroll.scrollTo(0)
    }

    fun selectPack(pack: StickerPack?) {
        if (selected?.id == pack?.id) return
        stickerJob?.cancel()
        stickerPages.reset()
        packOpening++
        selected = pack
        packStickers = emptyList()
        incompletePack = false
        packLoad = PickerLoad.Idle
    }

    val latestRecent by rememberUpdatedState(recent)
    fun loadRecent() {
        val data = index ?: return
        if (recentLoad == PickerLoad.Loading || recentLoad == PickerLoad.Ready) return
        val requestRevision = navigation.revision
        val ids = data.recent.take(80)
        recentLoad = PickerLoad.Loading
        scope.launch {
            try {
                val result = catalog.stickers(ids)
                ensureActive()
                serverRecent = result
                val received = (latestRecent + result).mapTo(mutableSetOf()) { it.id }
                incompleteRecent = ids.any { it !in received }
                recentLoad = PickerLoad.Ready
                if (selected == null) {
                    val choice = navigation.recentLoaded(requestRevision, packs.map { it.id }, received.isNotEmpty())
                    if (choice?.packId != null) selectPack(packs.find { it.id == choice.packId })
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                recentLoad = PickerLoad.Failed
            }
        }
    }

    fun loadCatalog() {
        if (catalogLoad == PickerLoad.Loading) return
        val requestRevision = navigation.revision
        catalogLoad = PickerLoad.Loading
        scope.launch {
            var attempt: StickerPageCursor.Attempt? = null
            try {
                var data = index ?: run {
                    val loaded = try { catalog.index() } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (initialPack == null) throw error
                        StickerIndex(listOf(initialPack), emptyList(), null)
                    }
                    ensureActive()
                    if (initialPack == null) loaded else loaded.copy(sets = (listOf(initialPack) + loaded.sets).distinct())
                }
                index = data
                val marker = data.marker
                if (!packPages.hasMore(data.sets) && marker != null) {
                    val more = catalog.page(marker)
                    ensureActive()
                    val current = index ?: data // A favorite may have changed while fetching the marker.
                    data = current.copy(
                        sets = (current.sets + more.sets).distinct(),
                        marker = markers.afterPage(marker, more.marker)
                    )
                    index = data
                }

                val next = packPages.begin(data.sets)
                attempt = next
                if (next != null) {
                    val loaded = catalog.packs(next.ids)
                    ensureActive()
                    if (packPages.complete(next)) {
                        packs = (packs + loaded).distinctBy { it.id }
                        val received = loaded.mapTo(mutableSetOf()) { it.id }
                        incompleteCatalog = incompleteCatalog || next.ids.any { it !in received }
                        if (selected == null && requestRevision == navigation.revision &&
                            initialPack != null && initialPack in next.ids && initialPack !in received
                        ) {
                            // A successful but incomplete response is not a request failure; don't retry forever.
                            missingDirectPack = true
                        }
                    }
                }
                catalogLoad = PickerLoad.Ready
                if (selected == null && !missingDirectPack) {
                    val direct = navigation.directPackLoaded(requestRevision, packs.map { it.id })
                    if (direct != null) {
                        // A direct pack entry does not depend on unrelated recent metadata.
                        selectPack(packs.first { it.id == direct })
                    } else if (recentLoad == PickerLoad.Idle) {
                        loadRecent()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                attempt?.let(packPages::fail)
                catalogLoad = PickerLoad.Failed
            }
        }
    }

    fun loadPackStickers() {
        val pack = selected ?: return
        if (packLoad == PickerLoad.Loading) return
        val attempt = stickerPages.begin(pack.ids)
        if (attempt == null) {
            if (!stickerPages.hasMore(pack.ids)) packLoad = PickerLoad.Ready
            return
        }
        packLoad = PickerLoad.Loading
        stickerJob = scope.launch {
            try {
                val loaded = stickerLane.withLock {
                    ensureActive()
                    catalog.stickers(attempt.ids)
                }
                ensureActive()
                if (stickerPages.complete(attempt)) {
                    packStickers = (packStickers + loaded).distinctBy { it.id }
                    val received = loaded.mapTo(mutableSetOf()) { it.id }
                    incompletePack = incompletePack || attempt.ids.any { it !in received }
                    packLoad = PickerLoad.Ready
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (stickerPages.fail(attempt)) packLoad = PickerLoad.Failed
            }
        }
    }

    LaunchedEffect(emoji, packOpening) {
        if (!emoji) {
            if (catalogLoad == PickerLoad.Idle) loadCatalog()
            if (selected != null && packLoad == PickerLoad.Idle) loadPackStickers()
        }
    }
    androidx.activity.compose.BackHandler {
        when (stickerPickerBack(preview != null, emoji, query.isNotEmpty())) {
            StickerPickerBack.ClosePreview -> preview = null
            StickerPickerBack.ClearQuery -> query = ""
            StickerPickerBack.Dismiss -> dismiss()
        }
    }
    val windowHeightDp = LocalConfiguration.current.screenHeightDp
    DividerLine()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val current = preview
        val availableHeightDp = if (constraints.hasBoundedHeight) maxHeight.value.toInt() else windowHeightDp
        val limit = if (emoji && current == null) {
            emojiPickerHeightDp(windowHeightDp, availableHeightDp).dp
        } else {
            windowHeightDp.dp * .53f
        }
        val emojiGridHeight = (limit - Metrics.touch - Metrics.gap * 3).coerceAtLeast(0.dp)
        Column(
            Modifier.fillMaxWidth().heightIn(max = limit).background(Palette.panel)
                .padding(Metrics.gap).semantics { paneTitle = "Эмодзи и стикеры" },
            verticalArrangement = Arrangement.spacedBy(Metrics.gap)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (current != null) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        IconControl(Symbol.Back, "Назад к стикерам", onClick = { preview = null })
                        BasicText("Стикер", style = Type.label, maxLines = 1)
                    }
                } else {
                    Row(
                        Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        FeatureButton("Эмодзи", emoji) { emoji = true }
                        FeatureButton("Стикеры", !emoji) { emoji = false }
                    }
                }
                IconControl(Symbol.Close, "Закрыть панель", onClick = dismiss)
            }

            // Keep the only close action visible while the warning, grid or preview body scrolls.
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(panelScroll),
                verticalArrangement = Arrangement.spacedBy(Metrics.gap)
            ) {
                if (current != null) {
                    StickerImage(current, Modifier.size(150.dp).align(Alignment.CenterHorizontally))
                    MessageActionText(
                        "Отправить стикер", { send(current) },
                        modifier = Modifier.align(Alignment.End), enabled = sendEnabled
                    )
                } else if (emoji) {
                    emojiFeedback?.let { feedback ->
                        BasicText(feedback, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                            style = uiStyle(color = Palette.danger, fontSize = 13.sp))
                    }
                    LazyVerticalGrid(GridCells.Adaptive(44.dp), Modifier.heightIn(max = emojiGridHeight), state = emojiGrid) {
                        items(emojiGroups) { item ->
                            Box(Modifier.size(46.dp).clickable(role = Role.Button) {
                                emojiFeedback = when (insert(item)) {
                                    is ComposerEmojiInsertion.Applied -> null
                                    ComposerEmojiInsertion.TooLong -> "В черновике не осталось места для этого эмодзи. Сократите текст или выделите фрагмент для замены."
                                    ComposerEmojiInsertion.DraftUnavailable -> "Эмодзи не вставлен. Проверьте черновик и положение курсора."
                                }
                                if (emojiFeedback != null) emojiFeedbackRevision++
                            }, contentAlignment = Alignment.Center) {
                                BasicText(item, style = uiStyle(fontSize = 23.sp))
                            }
                        }
                    }
                } else {
                    val hasMorePacks = index?.let { packPages.hasMore(it.sets) || it.marker != null } == true
                    LazyRow(state = packStrip, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        item {
                            FeatureButton("Недавние", selected == null) {
                                navigation.explicitChoice()
                                missingDirectPack = false
                                selectPack(null)
                                query = ""
                                if (recentLoad == PickerLoad.Idle) loadRecent()
                            }
                        }
                        items(packs, key = { it.id }) { pack ->
                            FeatureButton(pack.name, selected?.id == pack.id) {
                                if (selected?.id != pack.id) {
                                    navigation.explicitChoice()
                                    missingDirectPack = false
                                    selectPack(pack)
                                    query = ""
                                }
                            }
                        }
                        if (hasMorePacks)
                            item {
                                MessageActionText("Ещё наборы", ::loadCatalog, enabled = catalogLoad == PickerLoad.Ready)
                            }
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
                    if (catalogLoad == PickerLoad.Failed) {
                        MessageActionText("Не удалось загрузить наборы · Повторить", ::loadCatalog)
                    } else if (missingDirectPack) {
                        BasicText("Запрошенный набор недоступен", style = uiStyle(color = Palette.muted))
                    } else if (catalogLoad == PickerLoad.Ready && incompleteCatalog && !hasMorePacks) {
                        BasicText("Некоторые наборы недоступны", style = uiStyle(color = Palette.muted))
                    }
                    val pack = selected
                    val gridLoad = if (pack == null) recentLoad else packLoad
                    if (gridLoad == PickerLoad.Failed) {
                        if (pack == null) MessageActionText("Не удалось загрузить недавние · Повторить", ::loadRecent)
                        else MessageActionText("Не удалось загрузить стикеры · Повторить", ::loadPackStickers)
                    }
                    if (catalogLoad == PickerLoad.Loading || gridLoad == PickerLoad.Loading)
                        MicaLoadingIndicator(diameter = 24.dp)
                    val stickers = if (pack == null) remember(recent, serverRecent) {
                        (recent + serverRecent).distinctBy { it.id }
                    } else packStickers
                    val visible = remember(stickers, tagQuery) {
                        if (tagQuery.isActive) stickers.filter { tagQuery.matches(it.tags) } else stickers
                    }
                    val hasMoreStickers = pack != null && stickerPages.hasMore(pack.ids)
                    if (gridLoad == PickerLoad.Ready && visible.isEmpty()) {
                        val incomplete = if (pack == null) incompleteRecent else incompletePack
                        val emptyMessage = when {
                            !tagQuery.isActive && incomplete -> "Не все стикеры доступны"
                            !tagQuery.isActive -> "Пока нет стикеров"
                            hasMoreStickers || incomplete -> "В загруженных стикерах совпадений нет"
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
                        MessageActionText("Ещё стикеры", ::loadPackStickers, enabled = packLoad == PickerLoad.Ready)
                }
            }
        }
    }
}
