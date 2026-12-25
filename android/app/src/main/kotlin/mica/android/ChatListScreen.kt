package mica.android

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

@Composable
internal fun ChatListScreen(
    screen: ChatScreen, reset: () -> Unit, openChat: (Chat) -> Unit,
    ghostMode: Boolean, setGhost: (Boolean) -> Boolean,
    showDeletedMessages: Boolean, setShowDeletedMessages: (Boolean) -> Boolean,
    currentAppVersion: String,
    updateState: MimpUpdateState,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onCancelUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    passwordSetup: () -> PasswordSetup?
) {
    val context = LocalContext.current.applicationContext
    var query by rememberSaveable { mutableStateOf("") }
    val fullListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val listState = if (query.isBlank()) fullListState else searchListState

    var pinnedIds by remember(context) {
        mutableStateOf(LocalChatPins.read(context))
    }

    var pinTarget by rememberSaveable {
        mutableStateOf<String?>(null)
    }

    val stride = with(LocalDensity.current) { Metrics.chatHeight.toPx() }
    val haptic = LocalHapticFeedback.current

    var draggedId by remember { mutableStateOf<String?>(null) }
    var dragOrigin by remember { mutableIntStateOf(0) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    var originalOrder by remember {
        mutableStateOf<List<String>>(emptyList())
    }

    val available = remember(screen.chats) { screen.chats.mapTo(hashSetOf()) { it.id } }
    val visiblePinned = remember(pinnedIds, available) { pinnedIds.filter { it in available } }
    fun visiblePins(): List<String> = pinnedIds.filter { it in available }

    fun movePinWithoutDrag(id: String, delta: Int): Boolean {
        if (query.isNotBlank() || draggedId != null) return false
        val updated = moveAdjacentChatPin(pinnedIds, available, id, delta) ?: return false
        pinnedIds = updated
        LocalChatPins.save(context, updated)
        return true
    }

    fun startDrag(id: String) {
        val index = visiblePins().indexOf(id)
        if (index < 0) return

        originalOrder = pinnedIds.toList()
        draggedId = id
        dragOrigin = index
        dragDistance = 0f
        dragOffset = 0f
        pinTarget = null

        haptic.performHapticFeedback(
            HapticFeedbackType.LongPress
        )
    }

    fun moveDrag(id: String, delta: Float) {
        if (draggedId != id) return

        val visible = visiblePins()
        val current = visible.indexOf(id)

        if (current < 0) return

        dragDistance = (dragDistance + delta).coerceIn(
            -dragOrigin * stride,
            (visible.lastIndex - dragOrigin) * stride
        )

        val target = (
            dragOrigin + (dragDistance / stride).roundToInt()
        ).coerceIn(0, visible.lastIndex)

        if (target != current) {
            moveVisibleChatPinTo(pinnedIds, available, id, target)?.let { updated ->
                listState.requestScrollToItem(
                    listState.firstVisibleItemIndex,
                    listState.firstVisibleItemScrollOffset
                )
                pinnedIds = updated
            }
        }

        dragOffset = dragDistance -
            (target - dragOrigin) * stride
    }

    fun finishDrag(completed: Boolean) {
        if (draggedId == null) return

        if (completed) {
            LocalChatPins.save(context, pinnedIds)
        } else {
            pinnedIds = originalOrder
        }

        draggedId = null
        dragOffset = 0f
        dragDistance = 0f
    }

    var settings by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val ordered = remember(screen.chats, pinnedIds) { orderLocalChats(screen.chats, pinnedIds) }
    val chats = remember(ordered, query) { ordered.matching(query) }
    val selected = pinTarget?.let { id -> chats.find { it.id == id } }
    LaunchedEffect(available, draggedId) {
        if (draggedId?.let { it !in available } == true) finishDrag(false)
    }
    LaunchedEffect(pinTarget, selected?.id) {
        if (pinTarget != null && selected == null) pinTarget = null
    }
    fun toggle(id: String) {
        if (draggedId != null) return
        pinnedIds = LocalChatPins.toggle(context, id)
        pinTarget = null
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        if (query.isBlank() && (id in pinnedIds || listState.firstVisibleItemIndex == 0))
            listState.requestScrollToItem(0)
    }
    BackHandler(!settings && (pinTarget != null || query.isNotEmpty())) {
        if (pinTarget != null) pinTarget = null else {
            focus.clearFocus()
            query = ""
        }
    }
    Column(Modifier.fillMaxSize().background(Palette.canvas).safeDrawingPadding()) {
        if (settings) {
            SettingsScreen(
                screen = screen, passwordSetup = passwordSetup,
                ghost = ghostMode,
                setGhost = setGhost,
                showDeletedMessages = showDeletedMessages,
                setShowDeletedMessages = setShowDeletedMessages,
                currentAppVersion = currentAppVersion,
                updateState = updateState,
                onCheckUpdate = onCheckUpdate,
                onDownloadUpdate = onDownloadUpdate,
                onCancelUpdate = onCancelUpdate,
                onInstallUpdate = onInstallUpdate,
                reset = reset,
                back = { settings = false }
            )
        } else {
            Row(Modifier.fillMaxWidth().background(Palette.panel).heightIn(min = Metrics.topBar)
                .padding(start = if (selected == null) Metrics.edge else Metrics.small, end = Metrics.small),
                verticalAlignment = Alignment.CenterVertically) {
                if (selected == null) {
                    WindowMark()
                    Spacer(Modifier.width(Metrics.inset))
                    BasicText(androidx.compose.ui.res.stringResource(R.string.app_name), style = Type.title)
                    Spacer(Modifier.weight(1f))
                    ConnectionLabel(screen.connection)
                    Spacer(Modifier.width(Metrics.gap))
                    IconControl(Symbol.Settings, "Меню") { focus.clearFocus(); settings = true }
                } else {
                    IconControl(Symbol.Close, "Снять выделение") { pinTarget = null }
                    BasicText(selected.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = Type.label)
                    val action = if (selected.pinned) "Открепить" else "Закрепить"
                    Control(action, { toggle(selected.id) }) {
                        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LineIcon(if (selected.pinned) Symbol.Unpin else Symbol.Pin, 16.dp)
                            BasicText(action, style = Type.label)
                        }
                    }
                }
            }
            DividerLine()
            SearchField(query, "Поиск по чатам", Modifier.padding(horizontal = Metrics.inset, vertical = 10.dp)) {
                query = it
                pinTarget = null
                if (it.isNotBlank()) searchListState.requestScrollToItem(0)
            }
            DividerLine()
            if (chats.isEmpty()) {
                Column(Modifier.fillMaxWidth().padding(Metrics.edge), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(if (query.isBlank()) "Здесь появятся ваши чаты" else "Чаты не найдены", style = Type.label)
                    if (query.isNotBlank()) BasicText("Попробуйте другое название или очистите поиск.", style = Type.secondary)
                }
            }
            LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                items(chats, key = Chat::id, contentType = { "chat" }) { chat ->
                    val dragging = draggedId == chat.id
                    val pinIndex = if (query.isBlank() && chat.pinned) visiblePinned.indexOf(chat.id) else -1
                    val canReorder = pinIndex >= 0 && visiblePinned.size > 1
                    ChatRow(
                        chat = chat, selected = selected?.id == chat.id, canDrag = canReorder,
                        modifier = if (draggedId == null && query.isBlank()) Modifier.animateItem(
                            fadeInSpec = null, placementSpec = tween(Motion.normal), fadeOutSpec = null
                        ) else Modifier,
                        dragging = dragging, offset = { if (dragging) dragOffset else 0f },
                        open = {
                            focus.clearFocus()
                            if (selected != null) pinTarget = if (selected.id == chat.id) null else chat.id
                            else openChat(chat)
                        },
                        select = {
                            focus.clearFocus()
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            pinTarget = chat.id
                        },
                        togglePin = { toggle(chat.id) },
                        movePinUp = if (canReorder && pinIndex > 0) ({ movePinWithoutDrag(chat.id, -1) }) else null,
                        movePinDown = if (canReorder && pinIndex < visiblePinned.lastIndex) ({ movePinWithoutDrag(chat.id, 1) }) else null,
                        dragStart = { startDrag(chat.id) }, dragMove = { moveDrag(chat.id, it) },
                        dragEnd = { finishDrag(it) }
                    )
                }
            }
        }
    }
}

@Composable
internal fun SearchField(value: String, hint: String, modifier: Modifier = Modifier, change: (String) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val outline by animateColorAsState(if (focused) Palette.muted else Palette.line, tween(Motion.quick), label = "Query")
    BasicTextField(value, { change(it.take(256)) }, singleLine = true,
        textStyle = Type.label.copy(fontSize = 14.sp), cursorBrush = SolidColor(Palette.ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        modifier = modifier.fillMaxWidth().heightIn(min = Metrics.touch).clip(Metrics.pill)
            .background(Palette.control).border(Metrics.hairline, outline, Metrics.pill)
            .onFocusChanged { focused = it.isFocused }.semantics { contentDescription = hint },
        decorationBox = { field ->
            Row(Modifier.fillMaxWidth().padding(start = Metrics.inset), verticalAlignment = Alignment.CenterVertically) {
                LineIcon(Symbol.Search, 18.dp, Palette.muted)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) BasicText(hint, style = Type.label.copy(color = Palette.muted))
                    field()
                }
                if (value.isNotEmpty()) IconControl(Symbol.Close, "Очистить поиск") { change("") }
            }
        })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    chat: Chat, selected: Boolean, canDrag: Boolean, modifier: Modifier, dragging: Boolean,
    offset: () -> Float, open: () -> Unit, select: () -> Unit, togglePin: () -> Unit,
    movePinUp: (() -> Boolean)?, movePinDown: (() -> Boolean)?,
    dragStart: () -> Unit, dragMove: (Float) -> Unit, dragEnd: (Boolean) -> Unit
) {
    val background by animateColorAsState(when {
        dragging || selected -> Palette.hover
        chat.pinned -> Palette.panel
        else -> Palette.canvas
    }, tween(Motion.quick), label = "Chat state")
    var swipe by remember { mutableFloatStateOf(0f) }
    var touching by remember { mutableStateOf(false) }
    val x = animateFloatAsState(swipe, tween(if (touching) 0 else Motion.quick), label = "Return")
    val revealed by remember { derivedStateOf { touching || x.value != 0f } }
    val latestToggle by rememberUpdatedState(togglePin)
    val rightToLeft = LocalLayoutDirection.current == LayoutDirection.Rtl
    val revealWidth = with(LocalDensity.current) { 88.dp.toPx() }
    val swipeReveal = remember(revealWidth, rightToLeft) { ChatSwipeReveal(revealWidth, rightToLeft) }
    val pinLabel = if (chat.pinned) "Открепить" else "Закрепить"
    Box(modifier.fillMaxWidth().height(Metrics.chatHeight).zIndex(if (dragging) 2f else 0f)
        .then(if (dragging) Modifier.graphicsLayer { translationY = offset() } else Modifier)
        .then(if (revealed) Modifier.background(Palette.hover) else Modifier)) {
        if (revealed) {
            Column(Modifier.width(88.dp).align(Alignment.CenterEnd), horizontalAlignment = Alignment.CenterHorizontally) {
                LineIcon(if (chat.pinned) Symbol.Unpin else Symbol.Pin, 18.dp)
                BasicText(pinLabel, style = Type.metadata.copy(color = Palette.ink))
            }
        }
        Row(Modifier.fillMaxSize().drawWithContent {
            val delta = swipeReveal.shift(if (touching) swipe else x.value)
            if (delta == 0f) drawContent() else clipRect {
                translate(left = delta) { this@drawWithContent.drawContent() }
            }
        }.background(background)
            .pointerInput(chat.id, chat.pinned, swipeReveal) {
                detectHorizontalDragGestures(
                    onDragStart = { touching = true },
                    onDragCancel = { touching = false; swipe = 0f },
                    onDragEnd = {
                        val activate = swipeReveal.shouldActivate(swipe)
                        touching = false
                        swipe = 0f
                        if (activate) latestToggle()
                    }) { c, delta ->
                    val before = swipe
                    swipe = swipeReveal.drag(before, delta)
                    if (before != swipe || swipe > 0f) c.consume()
                }
            }.semantics {
                contentDescription = chat.title
                this.selected = selected
                customActions = buildList {
                    add(CustomAccessibilityAction(pinLabel) { latestToggle(); true })
                    movePinUp?.let { add(CustomAccessibilityAction("Переместить чат выше", it)) }
                    movePinDown?.let { add(CustomAccessibilityAction("Переместить чат ниже", it)) }
                }
            }.combinedClickable(onClick = open, onLongClick = select, onLongClickLabel = "Действия с чатом")
            .padding(start = Metrics.edge, end = if (canDrag) 0.dp else Metrics.edge),
            verticalAlignment = Alignment.CenterVertically) {
            ChatBadge(chat, 50.dp)
            Spacer(Modifier.width(Metrics.inset))
            Column(Modifier.weight(1f).padding(end = Metrics.gap), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = Type.body.copy(fontWeight = FontWeight.SemiBold))
                val preview = chat.preview?.takeIf { it.isNotBlank() }
                if (preview != null) BasicText(preview, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = Type.secondary.copy(color = if ((chat.unread ?: 0) > 0) Palette.ink else Palette.muted))
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (chat.time.isNotEmpty()) BasicText(chat.time, style = Type.metadata)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (chat.pinned) LineIcon(Symbol.Pin, 14.dp, Palette.muted)
                    if ((chat.unread ?: 0) > 0) {
                        Box(Modifier.background(Palette.line, Metrics.pill).defaultMinSize(22.dp, 22.dp)
                            .padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                            BasicText(chat.unread.toString() + if (chat.unreadLowerBound) "+" else "",
                                style = Type.label.copy(fontSize = 12.sp))
                        }
                    }
                }
            }
            if (canDrag) ChatDragHandle(Modifier.width(40.dp).fillMaxHeight(), open, dragStart, dragMove, dragEnd)
        }
        DividerLine(Modifier.align(Alignment.BottomStart).padding(start = 78.dp))
    }
}

@Composable
private fun ChatDragHandle(
    modifier: Modifier,
    open: () -> Unit,
    start: () -> Unit,
    move: (Float) -> Unit,
    finish: (Boolean) -> Unit
) {
    val latestOpen by rememberUpdatedState(open)
    val latestStart by rememberUpdatedState(start)
    val latestMove by rememberUpdatedState(move)
    val latestFinish by rememberUpdatedState(finish)

    Box(
        modifier
            .semantics {
                contentDescription =
                    "Переместить закреплённый чат"
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false
                    )

                    down.consume()

                    val shortPress = withTimeoutOrNull(
                        viewConfiguration.longPressTimeoutMillis
                    ) {
                        val up = waitForUpOrCancellation()

                        if (up != null) {
                            up.consume()
                            latestOpen()
                        }

                        true
                    }

                    if (shortPress == null) {
                        latestStart()

                        var completed = false

                        try {
                            completed = drag(down.id) { change ->
                                val delta = change.positionChange().y
                                change.consume()
                                latestMove(delta)
                            }
                        } finally {
                            latestFinish(completed)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) { LineIcon(Symbol.Grip, 18.dp, Palette.muted) }
}
