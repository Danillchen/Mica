package mica.android

import android.os.Bundle
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val model: ChatsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent {
            val screen by model.state.collectAsStateWithLifecycle()
            if (screen.connection == Connection.Ready) {
                MicaScreen(screen, model::reset)
            } else {
                AuthorizationScreen(screen, model::submit, model::retry, model::reset)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.start()
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.stop()
        super.onStop()
    }
}

private val gold = Color(0xFFF1C67B)
private val ink = Color(0xFFF3EFEB)
private val soft = Color(0xFFC7BDB4)
private val cardShape = RoundedCornerShape(22.dp)
private val surface = Brush.linearGradient(listOf(Color(0xFF302B24), Color(0xFF171717), Color(0xFF24211D)))
private val border = Brush.linearGradient(listOf(Color(0xFF514537), Color(0xFF2D2924), Color(0xFF40382D)))
private val graphite = Color(0xFF121212)

private enum class Glyph { Search, Pin, Compose, Menu }

@Composable
private fun Label(text: String, size: Int, color: Color = ink, weight: FontWeight = FontWeight.Normal,
                  modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = TextStyle(color, size.sp, weight),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun MicaScreen(screen: ChatScreen, reset: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var pinnedIds by remember(context) {
        mutableStateOf(LocalChatPins.read(context))
    }

    var pinTarget by rememberSaveable {
        mutableStateOf<String?>(null)
    }

    val stride = with(LocalDensity.current) { 81.dp.toPx() }
    val haptic = LocalHapticFeedback.current

    var draggedId by remember { mutableStateOf<String?>(null) }
    var dragOrigin by remember { mutableIntStateOf(0) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    var dragOffset by remember { mutableFloatStateOf(0f) }

    var originalOrder by remember {
        mutableStateOf<List<String>>(emptyList())
    }

    fun visiblePins(): List<String> =
        pinnedIds.filter { id ->
            screen.chats.any { it.id == id }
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
            val updated = pinnedIds.toMutableList()
            val destination = updated.indexOf(visible[target])

            updated.remove(id)
            updated.add(destination, id)

            listState.requestScrollToItem(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset
            )

            pinnedIds = updated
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

    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by rememberSaveable { mutableStateOf(false) }
    var compose by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(graphite)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Label(screen.connection.title, 29, weight = FontWeight.Normal, modifier = Modifier.weight(1f))
                Box(Modifier.size(42.dp).clip(CircleShape)
                    .semantics { contentDescription = "Меню" }.clickable(role = Role.Button) { menu = true },
                    contentAlignment = Alignment.Center) { Icon(Glyph.Menu, Modifier.size(22.dp), ink) }
            }
            BasicTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                textStyle = TextStyle(ink, 16.sp), cursorBrush = SolidColor(gold),
                modifier = Modifier.fillMaxWidth().height(49.dp).clip(CircleShape).background(surface).border(1.dp, border, CircleShape),
                decorationBox = { field ->
                    Row(Modifier.fillMaxSize().padding(horizontal = 17.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Glyph.Search, Modifier.size(22.dp))
                        Spacer(Modifier.width(12.dp))
                        Box(Modifier.weight(1f)) {
                            if (query.isEmpty()) Label("Поиск по чатам", 16, soft)
                            field()
                        }
                    }
                }
            )
            Spacer(Modifier.height(19.dp))
            val chats = orderLocalChats(
                screen.chats, pinnedIds
            ).matching(query)
            if (chats.isEmpty() && query.isNotBlank()) Label("Чаты не найдены", 15, soft)
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 100.dp)) {
                items(chats, key = Chat::id) { chat ->
                    ChatCard(
                        chat = chat,
                        open = { selected = chat.id },
                        longPress = { pinTarget = chat.id },
                        showMenu = pinTarget == chat.id,
                        dismissMenu = { pinTarget = null },
                        togglePin = {
                            pinnedIds = LocalChatPins.toggle(
                                context, chat.id
                            )
                            pinTarget = null
                            scope.launch {
                                listState.scrollToItem(0)
                            }
                        },
                        canDrag = chat.pinned && query.isBlank(),
                        dragging = draggedId == chat.id,
                        offset = if (draggedId == chat.id)
                            dragOffset else 0f,
                        dragStart = { startDrag(chat.id) },
                        dragMove = { moveDrag(chat.id, it) },
                        dragEnd = { finishDrag(it) }
                    )
                }
            }
        }
        Box(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 32.dp, bottom = 28.dp)
            .size(66.dp).shadow(13.dp, CircleShape, ambientColor = gold, spotColor = gold)
            .clip(CircleShape).background(Brush.linearGradient(listOf(Color(0xFFBF8D53), Color(0xFF34271E),
                Color(0xFF513A25), Color(0xFFC59257)))).border(1.dp, gold, CircleShape)
            .semantics { contentDescription = "Создать чат" }.clickable(role = Role.Button) { compose = true },
            contentAlignment = Alignment.Center) {
            Icon(Glyph.Compose, Modifier.size(28.dp))
        }
    }
    val chat = screen.chats.firstOrNull { it.id == selected }

    when {
        menu -> DemoDialog("Локальная сессия", "Удалить сохранённую сессию с этого устройства?",
            dismissed = { menu = false }, pin = reset, pinTitle = "Сбросить сессию")
        compose -> DemoDialog("Новый чат", "Создание чата пока недоступно.", dismissed = { compose = false })
        chat != null -> DemoDialog(chat.title, "Переписка пока недоступна в Android-версии.",
            dismissed = { selected = null })
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ChatCard(
    chat: Chat,
    open: () -> Unit,
    longPress: () -> Unit,
    showMenu: Boolean,
    dismissMenu: () -> Unit,
    togglePin: () -> Unit,
    canDrag: Boolean,
    dragging: Boolean,
    offset: Float,
    dragStart: () -> Unit,
    dragMove: (Float) -> Unit,
    dragEnd: (Boolean) -> Unit
) {
    Box(
        Modifier.fillMaxWidth()
            .height(73.dp)
            .zIndex(if (dragging) 2f else 0f)
    ) {
        Row(
            Modifier.matchParentSize()
                .graphicsLayer {
                    translationY = offset
                }
                .shadow(
                    if (dragging) 12.dp else 0.dp,
                    cardShape
                )
                .clip(cardShape)
                .background(surface)
                .border(
                    if (dragging) 1.5.dp else 1.dp,
                    if (dragging) SolidColor(gold) else border,
                    cardShape
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(53.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(surface),
                contentAlignment = Alignment.Center
            ) {
                ChatAvatar(chat)
            }

            Column(
                Modifier.weight(1f)
                    .padding(start = 13.dp, end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Label(
                    chat.title, 16,
                    weight = FontWeight.Normal
                )

                chat.preview?.let {
                    Label(it, 13, soft)
                }
            }

            Column(
                Modifier.height(47.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Label(chat.time, 12, soft)

                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(7.dp),
                    verticalAlignment =
                        Alignment.CenterVertically
                ) {
                    if ((chat.unread ?: 0) > 0) {
                        Box(
                            Modifier.size(24.dp)
                                .background(gold, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Label(
                                if (chat.unreadLowerBound)
                                    "${chat.unread}+"
                                else chat.unread.toString(),
                                14,
                                Color(0xFF231509),
                                FontWeight.Bold
                            )
                        }
                    }

                    if (chat.pinned) {
                        Box(
                            Modifier.size(19.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Glyph.Pin,
                                Modifier.size(17.dp)
                                    .semantics {
                                        contentDescription =
                                            "Закреплён"
                                    }
                            )
                        }
                    }
                }
            }
        }

        if (canDrag) {
            Row(
                Modifier.matchParentSize()
                    .clip(cardShape)
            ) {
                Box(
                    Modifier.weight(2f)
                        .fillMaxHeight()
                        .combinedClickable(
                            onClick = open,
                            onLongClick = longPress,
                            onLongClickLabel = "Действия с чатом"
                        )
                )

                ChatDragHandle(
                    modifier = Modifier.weight(1f)
                        .fillMaxHeight(),
                    open = open,
                    start = dragStart,
                    move = dragMove,
                    finish = dragEnd
                )
            }
        } else {
            Box(
                Modifier.matchParentSize()
                    .clip(cardShape)
                    .combinedClickable(
                        onClick = open,
                        onLongClick = longPress,
                        onLongClickLabel = "Действия с чатом"
                    )
            )
        }

        if (showMenu) {
            ChatPinPopup(
                pinned = chat.pinned,
                dismiss = dismissMenu,
                toggle = togglePin
            )
        }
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
            }
    )
}

@Composable
private fun ChatPinPopup(
    pinned: Boolean,
    dismiss: () -> Unit,
    toggle: () -> Unit
) {
    val margin = with(LocalDensity.current) {
        6.dp.roundToPx()
    }

    val position = remember(margin) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize
            ): IntOffset {
                val x = (
                    anchorBounds.right -
                        popupContentSize.width
                ).coerceIn(
                    0,
                    maxOf(
                        0,
                        windowSize.width -
                            popupContentSize.width
                    )
                )

                val below = anchorBounds.bottom + margin

                val y = if (
                    below + popupContentSize.height <=
                    windowSize.height
                ) {
                    below
                } else {
                    maxOf(
                        0,
                        anchorBounds.top -
                            popupContentSize.height - margin
                    )
                }

                return IntOffset(x, y)
            }
        }
    }

    Popup(
        popupPositionProvider = position,
        onDismissRequest = dismiss,
        properties = PopupProperties(focusable = true)
    ) {
        val shape = RoundedCornerShape(17.dp)

        Row(
            Modifier.width(210.dp)
                .height(55.dp)
                .shadow(12.dp, shape)
                .clip(shape)
                .background(Color(0xFF25221E))
                .border(
                    1.dp,
                    Color(0xFF514537),
                    shape
                )
                .clickable {
                    toggle()
                    dismiss()
                }
                .padding(horizontal = 17.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp)
        ) {
            Icon(
                Glyph.Pin,
                Modifier.size(20.dp),
                gold
            )

            Label(
                if (pinned) "Открепить" else "Закрепить",
                16
            )
        }
    }
}


@Composable
private fun AuthorizationScreen(
    screen: ChatScreen, submit: (AuthForm, String) -> Unit, retry: () -> Unit, reset: () -> Unit
) {
    val form = screen.form
    var value by remember(form) { mutableStateOf("") }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(graphite)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(21.dp))
            Label(screen.connection.title, 27)
            Spacer(Modifier.height(56.dp))
            if (form != null) {
                val prompt = when (form) {
                    AuthForm.Phone -> "Номер телефона"
                    AuthForm.Code -> "Код подтверждения"
                    AuthForm.Password -> "Пароль двухфакторной защиты"
                }
                Label(prompt, 22)
                Spacer(Modifier.height(12.dp))
                BasicText(
                    when (form) {
                        AuthForm.Phone -> "Введите номер с кодом страны."
                        AuthForm.Code -> "Введите одноразовый код, полученный от MAX."
                        AuthForm.Password -> "Введите постоянный пароль вашего аккаунта."
                    },
                    style = TextStyle(soft, 15.sp)
                )
                Spacer(Modifier.height(22.dp))
                val shape = RoundedCornerShape(20.dp)
                BasicTextField(
                    value = value,
                    onValueChange = { value = it.take(if (form == AuthForm.Password) 256 else 32) },
                    singleLine = true, textStyle = TextStyle(ink, 18.sp),
                    modifier = Modifier.fillMaxWidth().height(56.dp).clip(shape)
                        .background(surface).border(1.dp, border, shape).semantics { contentDescription = prompt },
                    cursorBrush = SolidColor(gold),
                    keyboardOptions = KeyboardOptions(keyboardType = when (form) {
                        AuthForm.Phone -> KeyboardType.Phone
                        AuthForm.Code -> KeyboardType.Number
                        AuthForm.Password -> KeyboardType.Password
                    }),
                    visualTransformation = if (form == AuthForm.Password) PasswordVisualTransformation() else VisualTransformation.None,
                    decorationBox = { field ->
                        Box(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) Label(if (form == AuthForm.Phone) "+7" else prompt, 16, soft)
                            field()
                        }
                    }
                )
                Spacer(Modifier.height(18.dp))
                AuthButton(if (form == AuthForm.Phone) "Получить код" else "Продолжить",
                    enabled = value.isNotBlank()) {
                    submit(form, value.trimIfPublic(form))
                    value = ""
                }
            }
            screen.error?.let { message ->
                Spacer(Modifier.height(12.dp))
                BasicText(message, style = TextStyle(soft, 16.sp))
                Spacer(Modifier.height(18.dp))
                AuthButton("Повторить", action = retry)
            }
            if (screen.resetAvailable) {
                Spacer(Modifier.height(12.dp))
                Label("Сбросить локальную сессию", 15, gold,
                    modifier = Modifier.clickable { confirmReset = true }.padding(vertical = 10.dp))
            }
        }
    }
    if (confirmReset) DemoDialog("Локальная сессия", "Удалить сохранённую сессию с этого устройства?",
        dismissed = { confirmReset = false }, pin = reset, pinTitle = "Сбросить сессию")
}

private fun String.trimIfPublic(form: AuthForm): String = if (form == AuthForm.Password) this else trim()

@Composable
private fun AuthButton(title: String, enabled: Boolean = true, action: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(49.dp).clip(CircleShape).background(surface)
        .border(1.dp, border, CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Label(title, 16, gold.copy(alpha = if (enabled) 1f else .45f))
    }
}

@Composable
private fun DemoDialog(title: String, message: String, dismissed: () -> Unit,
                       pin: (() -> Unit)? = null, pinTitle: String = "") {
    Dialog(onDismissRequest = dismissed) {
        Column(Modifier.fillMaxWidth().clip(cardShape).background(Color(0xFF211C18)).border(1.dp, border, cardShape).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Label(title, 21)
            BasicText(message, style = TextStyle(soft, 15.sp))
            if (pin != null) Label(pinTitle, 15, gold, modifier = Modifier.clickable { pin(); dismissed() }.padding(vertical = 5.dp))
            Label("Закрыть", 15, gold, modifier = Modifier.clickable(onClick = dismissed).padding(vertical = 5.dp))
        }
    }
}

@Composable
private fun Icon(glyph: Glyph, modifier: Modifier, color: Color = gold) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = w * .085f
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) =
            drawLine(color, Offset(x1 * w, y1 * h), Offset(x2 * w, y2 * h), stroke, StrokeCap.Round)
        when (glyph) {
            Glyph.Search -> {
                drawCircle(color, radius = w * .29f, center = Offset(w * .40f, h * .40f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                line(.60f, .62f, .90f, .91f)
            }
            Glyph.Menu -> for (y in listOf(.23f, .50f, .77f)) drawCircle(color, w * .08f, Offset(w * .50f, h * y))
            Glyph.Pin -> {
                drawPath(Path().apply {
                    moveTo(w * .57f, h * .08f); lineTo(w * .91f, h * .42f); lineTo(w * .70f, h * .49f)
                    lineTo(w * .58f, h * .78f); lineTo(w * .22f, h * .42f); lineTo(w * .49f, h * .28f); close()
                }, color)
                line(.42f, .60f, .09f, .93f)
            }
            Glyph.Compose -> {
                line(.16f, .66f, .72f, .10f); line(.72f, .10f, .92f, .30f); line(.92f, .30f, .36f, .86f)
                line(.36f, .86f, .10f, .92f); line(.10f, .92f, .16f, .66f); line(.60f, .22f, .80f, .42f)
            }
        }
    }
}
