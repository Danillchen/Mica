package mica.android

import mica.network.ChatAttachment

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import mica.network.Sticker
import mica.network.TextMark
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val conversationBackground = Color(0xFF121212)
private val conversationGold = Color(0xFFF1C67B)
private val conversationInk = Color(0xFFF3EFEB)
private val conversationMuted = Color(0xFFACA39A)
private val incomingSurface = Color(0xFF282829)
private val outgoingSurface = Color(0xFF493821)

@Composable
internal fun ConversationScreen(
    state: ConversationState,
    connection: Connection,
    fileTransfers: Map<ChatsViewModel.FileTransferKey, ChatsViewModel.FileTransfer>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadOlder: () -> Unit,
    onDraftChange: (String) -> Unit,
    onMessageViewed: (String, String) -> Unit,
    onFileDownload: (String, ChatAttachment.File) -> Unit,
    ghostMode: Boolean,
    screenActive: Boolean,
    onAcknowledgeUnconfirmed: () -> Unit,
    galleryAccess: GalleryAccess,
    galleryAccessRevision: Int,
    onGalleryPermission: () -> Unit,
    onSelectAttachment: (OutgoingAttachmentType) -> Unit,
    onSelectPhotos: (List<android.net.Uri>) -> Unit,
    outgoingAttachments: List<OutgoingAttachment>,
    onRemoveAttachment: (String) -> Unit,
    preparingAttachments: Boolean,
    uploadProgress: ChatsViewModel.UploadProgress?,
    onCancelUpload: () -> Unit,
    destinationChats: List<Chat>,
    onReply: (ConversationMessage) -> Unit,
    onEdit: (ConversationMessage) -> Unit,
    onCancelMode: () -> Unit,
    onDeleteMessages: (List<ConversationMessage>, Boolean) -> Unit,
    onForwardMessages: (List<ConversationMessage>, Chat) -> Unit,
    catalog: MessageCatalog,
    onReact: (ConversationMessage, String) -> Unit,
    onSendSticker: (Sticker) -> Unit,
    onMarks: (List<TextMark>) -> Unit,
    onPin: (ConversationMessage?, Boolean) -> Unit,
    onOptions: (mica.network.Delivery) -> Unit,
    onPoll: (mica.protocol.Value.Object) -> Unit,
    onSend: () -> Unit
) {
    var details by remember(state.chat.id) { mutableStateOf<ConversationMessage?>(null) }
    var tools by remember(state.chat.id) { mutableStateOf(false) }
    var lookup by remember(state.chat.id) { mutableStateOf<String?>(null) }
    var pollEditor by remember(state.chat.id) { mutableStateOf(false) }
    var pinTarget by remember(state.chat.id) { mutableStateOf<ConversationMessage?>(null) }
    var unpin by remember(state.chat.id) { mutableStateOf(false) }
    var packId by remember(state.chat.id) { mutableStateOf<Long?>(null) }
    val canReact = screenActive && connection == Connection.Ready && state.chat.canWriteMessages()
    details?.let { ReactionDetails(catalog, state.chat, it) { details = null } }
    var sheetOpen by rememberSaveable(state.chat.id) { mutableStateOf(false) }
    var menuId by remember(state.chat.id) { mutableStateOf<String?>(null) }
    var selectedIds by remember(state.chat.id) { mutableStateOf(emptySet<String>()) }
    var forward by remember(state.chat.id) { mutableStateOf(emptyList<ConversationMessage>()) }
    var deleting by remember(state.chat.id) { mutableStateOf(emptyList<ConversationMessage>()) }
    val context = LocalContext.current
    val draftKey = state.chat.id to state.editing?.id
    val input = remember(draftKey) { mutableStateOf(TextFieldValue(state.draft, TextRange(state.draft.length))) }
    val selected = state.messages.filter { it.id in selectedIds && !it.removed }
    val selectedRights = selected.map { messageActionRights(state.chat, it) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    BackHandler {
        when {
            sheetOpen -> sheetOpen = false
            selectedIds.isNotEmpty() -> selectedIds = emptySet()
            state.editing != null || state.reply != null -> onCancelMode()
            else -> onBack()
        }
    }
    LaunchedEffect(screenActive) {
        if (!screenActive) {
            sheetOpen = false
            menuId = null
            selectedIds = emptySet()
            forward = emptyList()
            deleting = emptyList()
        }
    }



    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    fun jumpToMessage(id: String) {
        val index = state.messages.indexOfFirst { it.id == id && !it.removed }
        if (index >= 0) {
            scope.launch { listState.animateScrollToItem(index) }
        } else {
            android.widget.Toast.makeText(context, "Оригинал недоступен в загруженной истории.",
                android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    val canPublish = canReact && state.status == ConversationStatus.Ready && !state.sending &&
        state.editing == null && !state.loadingOlder && !state.sendUnconfirmed && !preparingAttachments
    if (tools) ToolDialog("Переписка", { tools = false }) {
        MessageActionText("Поиск сообщений", { tools = false; lookup = "search" })
        MessageActionText("Отложенные сообщения", { tools = false; lookup = "delayed" })
        if (state.chat.canWriteMessages()) MessageActionText("Создать опрос", {
            tools = false; pollEditor = true
        }, enabled = canPublish)
    }
    if (pollEditor && canPublish) PollEditor(onPoll) { keyboard?.hide(); pollEditor = false }
    lookup?.let {
        MessageLookup(state, catalog, it == "delayed", it.takeUnless { key -> key == "search" || key == "delayed" },
            ::jumpToMessage, { lookup = null })
    }
    if (pinTarget != null || unpin) {
        val dismiss = { pinTarget = null; unpin = false }
        ToolDialog(if (unpin) "Открепить сообщение?" else "Закрепить сообщение?", dismiss) {
            BasicText("Изменение видно участникам чата.", style = TextStyle(color = conversationMuted))
            if (unpin) MessageActionText("Открепить", { onPin(null, false); dismiss() }, enabled = canReact)
            else {
                MessageActionText("Закрепить без уведомления", { onPin(pinTarget, false); dismiss() }, enabled = canReact)
                MessageActionText("Закрепить и уведомить", { onPin(pinTarget, true); dismiss() }, enabled = canReact)
            }
        }
    }
    packId?.let { id ->
        StickerPicker(catalog, state.chat, emptyList(), id, canPublish,
            insert = { packId = null; onDraftChange(state.draft + it) },
            send = { packId = null; onSendSticker(it) }, dismiss = { packId = null })
    }

    fun copyMessages(messages: List<ConversationMessage>) {
        val text = messages.mapNotNull { it.text?.takeIf(String::isNotBlank) }.joinToString("\n")
        if (text.isNotEmpty()) {
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Сообщение", text))
        }
    }

    fun toggleSelected(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    state.messages.firstOrNull { it.id == menuId && !it.removed }?.let { message ->
        val rights = messageActionRights(state.chat, message)
        MessageContextMenu(
            rights, reactions = message.extras.reactions,
            onReact = if (canReact) { emoji -> onReact(message, emoji) } else null,
            onDetails = { details = message },
            pinned = state.chat.pinnedMessage?.id == message.id,
            onPin = if (canReact) {{
                if (state.chat.pinnedMessage?.id == message.id) unpin = true else pinTarget = message
            }} else null,
            onPack = message.extras.sticker?.setId?.let { id -> { packId = id } },
            onDismiss = { menuId = null }, onReply = { onReply(message) },
            onCopy = { copyMessages(listOf(message)) }, onForward = { forward = listOf(message) },
            onEdit = { onEdit(message) }, onDelete = { deleting = listOf(message) },
            onSelect = { toggleSelected(message.id) }
        )
    }

    if (forward.isNotEmpty()) {
        ForwardDestinationDialog(destinationChats, onDismiss = { forward = emptyList() }) { destination ->
            onForwardMessages(forward, destination)
            forward = emptyList()
            selectedIds = emptySet()
        }
    }
    if (deleting.isNotEmpty()) {
        DeleteMessagesDialog(
            deleting.size, deleting.all { messageActionRights(state.chat, it).deleteForEveryone },
            onDismiss = { deleting = emptyList() }
        ) { forEveryone ->
            onDeleteMessages(deleting, forEveryone)
            deleting = emptyList()
            selectedIds = emptySet()
        }
    }





    val showScrollDown by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo
                .lastOrNull()?.index ?: 0

            layout.totalItemsCount > 0 &&
                layout.totalItemsCount - 1 - lastVisible > 2
        }
    }

    var initialScrollDone by remember(state.chat.id) {
        mutableStateOf(false)
    }

    val latestState by rememberUpdatedState(state)

    val latestViewedCallback by
        rememberUpdatedState(onMessageViewed)

    // Observe visible incoming messages only.
    LaunchedEffect(
        state.chat.id,
        initialScrollDone,
        ghostMode,
        screenActive
    ) {
        if (
            !initialScrollDone ||
            ghostMode ||
            !screenActive
        ) return@LaunchedEffect

        snapshotFlow {
            val current = latestState

            if (
                current.status != ConversationStatus.Ready ||
                current.chat.isSelf
            ) {
                null
            } else {
                val layout = listState.layoutInfo

                val visibleIds =
                    layout.visibleItemsInfo
                        .filter { item ->
                            val visibleStart = maxOf(
                                item.offset,
                                layout.viewportStartOffset
                            )

                            val visibleEnd = minOf(
                                item.offset + item.size,
                                layout.viewportEndOffset
                            )

                            val visibleSize =
                                (visibleEnd - visibleStart)
                                    .coerceAtLeast(0)

                            val requiredSize = minOf(
                                item.size,
                                layout.viewportEndOffset -
                                    layout.viewportStartOffset
                            )

                            requiredSize > 0 &&
                                visibleSize >=
                                    requiredSize * 0.5f
                        }
                        .mapNotNull {
                            it.key as? String
                        }
                        .toHashSet()

                current.messages.lastOrNull {
                    it.id in visibleIds &&
                    !it.outgoing &&
                    !it.removed &&
                    it.senderId != null &&
                    it.time != null
                }?.id
            }
        }.collect { messageId ->
            if (messageId != null) {
                latestViewedCallback(
                    state.chat.id,
                    messageId
                )
            }
        }
    }


    var previousLastMessageId by remember(state.chat.id) {
        mutableStateOf<String?>(null)
    }

    var handledScrollVersion by remember(state.chat.id) {
        mutableLongStateOf(state.scrollToBottomVersion)
    }

    var followingLatest by remember(state.chat.id) {
        mutableStateOf(true)
    }

    LaunchedEffect(state.chat.id, initialScrollDone) {
        if (!initialScrollDone) return@LaunchedEffect

        snapshotFlow {
            val layout = listState.layoutInfo

            val lastVisible =
                layout.visibleItemsInfo
                    .lastOrNull()?.index ?: -1

            layout.totalItemsCount > 0 &&
                lastVisible >= layout.totalItemsCount - 2
        }.collect { nearBottom ->
            followingLatest = nearBottom
        }
    }

    // Unified scroll controller.
    LaunchedEffect(
        state.chat.id,
        state.messages.lastOrNull()?.id,
        state.scrollToBottomVersion,
        initialScrollDone
    ) {
        val latest = state.messages.lastOrNull()
            ?: return@LaunchedEffect

        val previous = previousLastMessageId

        val explicitScroll =
            state.scrollToBottomVersion !=
                handledScrollVersion

        val newMessage =
            previous != null &&
                previous != latest.id

        previousLastMessageId = latest.id

        handledScrollVersion =
            state.scrollToBottomVersion

        if (!initialScrollDone) {
            return@LaunchedEffect
        }

        val shouldScroll =
            explicitScroll ||
                (newMessage && followingLatest)

        if (!shouldScroll) {
            return@LaunchedEffect
        }

        // Wait for the updated list layout.
        withFrameNanos { }

        if (listState.canScrollForward) {
            listState.animateScrollToItem(
                state.messages.lastIndex
            )
        }
    }

    val latestLoadOlder by rememberUpdatedState(onLoadOlder)

    LaunchedEffect(state.chat.id, state.status) {
        if (
            state.status == ConversationStatus.Ready &&
            state.messages.isNotEmpty()
        ) {
            listState.scrollToItem(state.messages.lastIndex)
            initialScrollDone = true
        } else {
            initialScrollDone = false
        }
    }

    // Prefetch history before the user reaches the top.
    LaunchedEffect(state.chat.id, initialScrollDone) {
        if (!initialScrollDone) return@LaunchedEffect

        var previousIndex = listState.firstVisibleItemIndex
        var previousOffset = listState.firstVisibleItemScrollOffset

        var requestedBoundary: String? = null

        snapshotFlow {
            Pair(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset
            )
        }.collect { (index, offset) ->

            val movingTowardsOlder =
                index < previousIndex ||
                (
                    index == previousIndex &&
                    offset < previousOffset
                )

            previousIndex = index
            previousOffset = offset

            val current = latestState

            val boundary =
                current.messages.firstOrNull()?.id

            if (
                movingTowardsOlder &&
                listState.isScrollInProgress &&
                index <= 20 &&
                boundary != null &&
                boundary != requestedBoundary &&
                current.status == ConversationStatus.Ready &&
                current.hasMore &&
                !current.loadingOlder &&
                !current.olderError
            ) {
                requestedBoundary = boundary
                latestLoadOlder()
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(conversationBackground)
                .safeDrawingPadding()
        ) {
            if (selected.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFF1B1A18)).padding(horizontal = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MessageActionText("Закрыть", { selectedIds = emptySet() })
                    BasicText(selected.size.toString(), Modifier.weight(1f),
                        style = TextStyle(color = conversationInk, fontSize = 16.sp))
                    if (selectedRights.any { it.copy }) MessageActionText("Копировать", { copyMessages(selected) })
                    if (selectedRights.all { it.forward }) MessageActionText("Переслать", { forward = selected })
                    if (selectedRights.all { it.delete }) MessageActionText("Удалить", { deleting = selected })
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1B1A18))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(44.dp)
                            .semantics {
                                contentDescription = "Назад"
                            }
                            .clickable(
                                role = Role.Button,
                                onClick = onBack
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        BasicText(
                            "‹",
                            style = TextStyle(
                                color = conversationGold,
                                fontSize = 36.sp
                            )
                        )
                    }

                    Box(Modifier.size(38.dp).clip(CircleShape).background(avatarBrush(state.chat.id)),
                        contentAlignment = Alignment.Center) { ChatAvatar(state.chat) }
                    Spacer(Modifier.width(12.dp))

                    BasicText(
                        text = state.chat.title,
                        modifier = Modifier.weight(1f),
                        style = TextStyle(
                            color = conversationInk,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    ChatMenuButton { focusManager.clearFocus(); keyboard?.hide(); tools = true }
                }
            }
            if (!state.sending && selected.isEmpty() && input.value.text == state.draft)
                FormatBar(input.value, state.marks, onMarks)
            state.chat.pinnedMessage?.let { pin ->
                Row(Modifier.fillMaxWidth().background(Color(0xFF24211D)).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    BasicText("Закреплено · ${pin.text}", Modifier.weight(1f).clickable {
                        if (state.messages.any { it.id == pin.id }) jumpToMessage(pin.id) else lookup = pin.id
                    }.padding(vertical = 10.dp), style = TextStyle(color = conversationGold, fontSize = 14.sp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (canReact) FeatureButton("×", hint = "Открепить сообщение") { unpin = true }
                }
            }

            if (connection != Connection.Ready) {
                BasicText(connection.title, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
                    style = TextStyle(color = conversationGold, fontSize = 12.sp))
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color(0xFF302820))
            )

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                ConversationBackdrop()
                when (state.status) {
                    ConversationStatus.Loading -> {
                        BasicText(
                            "Загрузка сообщений...",
                            modifier = Modifier.align(Alignment.Center),
                            style = TextStyle(
                                color = conversationMuted,
                                fontSize = 15.sp
                            )
                        )
                    }

                    ConversationStatus.Error -> {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp),
                            horizontalAlignment =
                                Alignment.CenterHorizontally,
                            verticalArrangement =
                                Arrangement.spacedBy(16.dp)
                        ) {
                            BasicText(
                                state.error ?: "Ошибка загрузки",
                                style = TextStyle(
                                    color = conversationMuted,
                                    fontSize = 15.sp
                                )
                            )

                            BasicText(
                                "Повторить",
                                modifier = Modifier
                                    .clickable(
                                        role = Role.Button,
                                        onClick = onRetry
                                    )
                                    .padding(12.dp),
                                style = TextStyle(
                                    color = conversationGold,
                                    fontSize = 16.sp
                                )
                            )
                        }
                    }

                    ConversationStatus.Ready -> {
                        if (state.messages.isEmpty()) {
                            BasicText(
                                "Нет сообщений",
                                modifier = Modifier.align(Alignment.Center),
                                style = TextStyle(
                                    color = conversationMuted,
                                    fontSize = 15.sp
                                )
                            )
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .alpha(
                                        if (initialScrollDone) 1f else 0f
                                    ),
                                contentPadding = PaddingValues(
                                    horizontal = 12.dp,
                                    vertical = 14.dp
                                ),
                                verticalArrangement =
                                    Arrangement.spacedBy(6.dp)
                            ) {
                                itemsIndexed(
                                    items = state.messages,
                                    key = { _, message -> message.id }
                                ) { index, message ->

                                    val day = messageDay(message.time)

                                    val previousDay =
                                        state.messages
                                            .getOrNull(index - 1)
                                            ?.let {
                                                messageDay(it.time)
                                            }

                                    Column(
                                        Modifier.fillMaxWidth().animateItem(fadeInSpec = tween(175),
                                            placementSpec = tween(195), fadeOutSpec = tween(105))
                                    ) {
                                        if (
                                            day != null &&
                                            (
                                                index == 0 ||
                                                day != previousDay
                                            )
                                        ) {
                                            ConversationDateSeparator(day)
                                        }

                                        ConversationBubble(
                                message = message, chat = state.chat, catalog = catalog,
                                onReact = if (canReact && selected.isEmpty()) { emoji -> onReact(message, emoji) } else null,
                                onDetails = { details = message },
                                selected = message.id in selectedIds,
                                selectionMode = selected.isNotEmpty(),
                                onSelect = { toggleSelected(message.id) },
                                onMenu = if (screenActive && !message.removed) {{ menuId = message.id }} else null,
                                onSwipeReply = if (screenActive && selected.isEmpty() &&
                                    messageActionRights(state.chat, message).reply) {{ onReply(message) }} else null,
                                onQuote = message.link?.takeIf {
                                    it.kind == mica.network.MessageLinkKind.Reply &&
                                        (it.chatId == null || it.chatId.toString() == state.chat.id)
                                }?.messageId?.toString()?.let { id -> { jumpToMessage(id) } },
                                fileTransfers = fileTransfers
                                    .filterKeys {
                                        it.chatId == state.chat.id &&
                                        it.messageId == message.id
                                    }
                                    .mapKeys { it.key.fileId },
                                onFileAction =
                                    if (screenActive) {
                                        { attachment ->
                                            onFileDownload(
                                                message.id,
                                                attachment
                                            )
                                        }
                                    } else {
                                        null
                                    }
                            )
                                    }
                                }
                            }

                            if (state.loadingOlder || state.olderError) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(top = 8.dp)
                                        .clip(RoundedCornerShape(18.dp))
                                        .background(Color(0xEE242424))
                                        .padding(
                                            horizontal = 12.dp,
                                            vertical = 8.dp
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (state.loadingOlder) {
                                        HistoryLoadingIndicator()
                                    } else {
                                        BasicText(
                                            "Повторить загрузку",
                                            modifier = Modifier.clickable(
                                                onClick = onLoadOlder
                                            ),
                                            style = TextStyle(
                                                color = conversationGold,
                                                fontSize = 13.sp
                                            )
                                        )
                                    }
                                }
                            }

                            if (showScrollDown && initialScrollDone) {
                                Box(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(16.dp)
                                        .size(46.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF302820))
                                        .border(
                                            1.dp,
                                            Color(0xFF51402C),
                                            CircleShape
                                        )
                                        .semantics {
                                            contentDescription =
                                                "К последнему сообщению"
                                        }
                                        .clickable(role = Role.Button) {
                                            scope.launch {
                                                val last = listState
                                                    .layoutInfo.totalItemsCount - 1

                                                if (last >= 0) {
                                                    listState.scrollToItem(last)
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Canvas(Modifier.size(21.dp)) {
                                        val stroke = 2.dp.toPx()

                                        drawLine(
                                            color = conversationGold,
                                            start = Offset(
                                                size.width * 0.22f,
                                                size.height * 0.38f
                                            ),
                                            end = Offset(
                                                size.width * 0.50f,
                                                size.height * 0.66f
                                            ),
                                            strokeWidth = stroke,
                                            cap = StrokeCap.Round
                                        )

                                        drawLine(
                                            color = conversationGold,
                                            start = Offset(
                                                size.width * 0.50f,
                                                size.height * 0.66f
                                            ),
                                            end = Offset(
                                                size.width * 0.78f,
                                                size.height * 0.38f
                                            ),
                                            strokeWidth = stroke,
                                            cap = StrokeCap.Round
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (
                state.status == ConversationStatus.Ready &&
                state.chat.kind in setOf(
                    mica.network.ChatKind.DIALOG,
                    mica.network.ChatKind.GROUP
                )
            ) {
                state.sendError?.let { error ->
                    BasicText(
                        error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = 16.dp,
                                vertical = 5.dp
                            ),
                        style = TextStyle(
                            color = Color(0xFFE0A58D),
                            fontSize = 12.sp
                        )
                    )
                }

                if (state.sendUnconfirmed) {
                    BasicText(
                        "Я проверил историю — разблокировать отправку",
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                onClick = onAcknowledgeUnconfirmed
                            )
                            .padding(
                                horizontal = 16.dp,
                                vertical = 8.dp
                            ),
                        style = TextStyle(
                            color = conversationGold,
                            fontSize = 13.sp
                        )
                    )
                }

                val draftBytes =
                    state.draft.toByteArray(Charsets.UTF_8).size

                if (draftBytes > 4096) {
                    BasicText(
                        "Превышен допустимый размер сообщения",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = 16.dp,
                                vertical = 5.dp
                            ),
                        style = TextStyle(
                            color = Color(0xFFE0A58D),
                            fontSize = 12.sp
                        )
                    )
                }

                if (outgoingAttachments.isNotEmpty()) {

                    OutgoingAttachmentPanel(
                        attachments = outgoingAttachments,
                        removalEnabled =
                            screenActive &&
                                state.editing == null && !state.sending &&
                            !preparingAttachments,
                        onRemove = onRemoveAttachment
                    )
                }

                if (preparingAttachments) {

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {

                        MicaLoadingIndicator(
                            diameter = 22.dp
                        )
                    }
                }

                if (uploadProgress != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            val percent = (uploadProgress.fraction * 100).toInt()
                            BasicText(
                                if (uploadProgress.processing) "Обработка документа… ($percent%)"
                                else "Загрузка вложений… $percent%",
                                style = TextStyle(color = conversationMuted, fontSize = 13.sp)
                            )
                            Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp)
                                .background(outgoingSurface)) {
                                Box(Modifier.fillMaxWidth(uploadProgress.fraction.coerceIn(0f, 1f))
                                    .fillMaxHeight().background(conversationGold))
                            }
                        }
                        BasicText(
                            "Отменить",
                            modifier = Modifier.clickable(enabled = screenActive, role = Role.Button,
                                onClick = onCancelUpload).padding(8.dp),
                            style = TextStyle(color = conversationGold, fontSize = 14.sp)
                        )
                    }
                }

                state.editing?.let {
                    MessageComposerMode("Редактирование", it.quoteText(), onCancelMode)
                }
                state.reply?.let {
                    val link = it.replyLink(state.chat)
                    MessageComposerMode(
                        link.sourceName?.let { name -> "Ответ • $name" } ?: "Ответ",
                        it.quoteText(), onCancelMode, { jumpToMessage(it.id) }
                    )
                }

                MessageComposer(
                    text = state.draft,
                    chat = state.chat,
                    members = remember(state.chat, state.messages) {
                        if (state.chat.kind == mica.network.ChatKind.GROUP)
                            state.messages.filterNot { it.outgoing }.mapNotNull { it.senderId }.distinct().associateWith { "" } + state.chat.members
                        else emptyMap()
                    },
                    onOptions = onOptions,
                    draftKey = draftKey, input = input,
                    marks = state.marks,
                    onMarks = onMarks,
                    catalog = catalog,
                    recent = state.messages.asReversed().mapNotNull { it.extras.sticker }.distinctBy { it.id }.take(40),
                    onSendSticker = onSendSticker,
                    stickersAllowed = connection == Connection.Ready && !state.loadingOlder && state.chat.canWriteMessages(),
                    onTextChange = onDraftChange,
                    onSend = onSend,
                    onOpenAttachments = {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        sheetOpen = true
                    },
                    attachmentEnabled =
                        state.editing == null && screenActive &&
                        !preparingAttachments &&
                        state.status == ConversationStatus.Ready &&
                        !state.sending &&
                        !state.sendUnconfirmed,
                    sendingEnabled =
                        connection == Connection.Ready && screenActive &&
                        !preparingAttachments &&
                        !state.sending &&
                        !state.loadingOlder &&
                        !state.sendUnconfirmed &&
                        mica.network.ChatSend.validContent(
                            state.draft,
                            state.editing?.let { if (it.hasAttachments) 1 else 0 } ?: outgoingAttachments.size
                        ),
                    sending = state.sending
                )
            }
        }
        AttachmentSheet(
            visible = screenActive && sheetOpen,
            access = galleryAccess,
            accessRevision = galleryAccessRevision,
            existing = outgoingAttachments,
            onDismiss = { sheetOpen = false },
            onPermission = onGalleryPermission,
            onSystemPicker = { type ->
                sheetOpen = false
                onSelectAttachment(type)
            },
            onPhotos = {
                sheetOpen = false
                onSelectPhotos(it)
            }
        )
    }
}

@Composable
private fun ConversationBubble(
    message: ConversationMessage,
    chat: Chat,
    catalog: MessageCatalog,
    onReact: ((String) -> Unit)?,
    onDetails: () -> Unit,
    selected: Boolean,
    selectionMode: Boolean,
    onSelect: () -> Unit,
    onMenu: (() -> Unit)?,
    onSwipeReply: (() -> Unit)?,
    onQuote: (() -> Unit)?,
    fileTransfers: Map<String, ChatsViewModel.FileTransfer> = emptyMap(),
    onFileAction: ((ChatAttachment.File) -> Unit)? = null
) {
    val outgoing = message.outgoing
    val maxBubble = (LocalConfiguration.current.screenWidthDp.dp * if (selectionMode) .71f else .81f).coerceAtMost(490.dp)
    val plainSticker = message.extras.sticker != null && message.text.isNullOrBlank() && message.link == null
    val tint by animateColorAsState(
        if (selected) Color(0xFF655033) else if (plainSticker && message.extras.sticker?.url != null) Color.Transparent
        else if (outgoing) outgoingSurface else incomingSurface, tween(150), label = "Message selection")
    var drag by remember(message.id) { mutableFloatStateOf(0f) }
    val slide by animateFloatAsState(drag, tween(if (drag == 0f) 180 else 45), label = "Swipe reply")
    val latestReply by rememberUpdatedState(onSwipeReply)

    val shape = RoundedCornerShape(
        topStart = 17.dp,
        topEnd = 17.dp,
        bottomStart = if (outgoing) 17.dp else 4.dp,
        bottomEnd = if (outgoing) 4.dp else 17.dp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement =
            if (outgoing) Arrangement.End
            else Arrangement.Start
    ) {
        if (selectionMode && !message.removed) {
            BasicText(
                if (selected) "●" else "○",
                Modifier.semantics { this.selected = selected }
                    .clickable(role = Role.Checkbox, onClick = onSelect).padding(8.dp),
                style = TextStyle(color = conversationGold, fontSize = 17.sp)
            )
        }
        val gesture = if (onSwipeReply == null) Modifier else Modifier.pointerInput(message.id) {
            var distance = 0f
            detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                if (distance > 56.dp.toPx()) latestReply?.invoke()
                drag = 0f
            }, onDragCancel = { drag = 0f }) { change, amount ->
                distance = (distance + amount).coerceIn(0f, 84.dp.toPx())
                drag = distance * .7f
                change.consume()
            }
        }
        val actions = when {
            selectionMode && !message.removed -> Modifier.clickable(onClick = onSelect)
            onMenu != null -> Modifier.combinedClickable(
                onClick = onMenu, onLongClickLabel = "Действия с сообщением", onLongClick = onMenu,
                onDoubleClick = onReact?.let { react -> { react("👍") } }
            )
            else -> Modifier
        }
        Column(
            Modifier
                .widthIn(min = 62.dp, max = maxBubble)
                .graphicsLayer { translationX = slide }
                .clip(shape)
                .then(gesture)
                .then(actions)
                .background(tint)
                .animateContentSize(tween(160))
                .padding(
                    horizontal = 12.dp,
                    vertical = 7.dp
                )
        ) {
            if (chat.kind == mica.network.ChatKind.GROUP && !message.outgoing && !message.removed)
                message.senderId?.let { id ->
                    BasicText(chat.members[id]?.takeIf(String::isNotBlank) ?: "ID $id",
                        style = TextStyle(color = conversationGold, fontSize = 13.sp))
                }
            val messageLink = message.link

            if (
                !message.removed &&
                messageLink != null
            ) {

                val linkTitle = when (
                    messageLink.kind
                ) {

                    mica.network.MessageLinkKind.Forward ->
                        "Пересланное сообщение"

                    mica.network.MessageLinkKind.Reply ->
                        "Ответ на сообщение"
                }

                BasicText(
                    text = linkTitle,
                    modifier = Modifier.clickable(enabled = onQuote != null && !selectionMode) { onQuote?.invoke() },
                    style = TextStyle(
                        color = conversationGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                )

                val detail = when (
                    messageLink.kind
                ) {

                    mica.network.MessageLinkKind.Forward ->
                        messageLink.sourceName

                    mica.network.MessageLinkKind.Reply ->
                        messageLink.previewText
                }

                if (!detail.isNullOrBlank()) {

                    BasicText(
                        text = detail,
                        modifier = Modifier.clickable(enabled = onQuote != null && !selectionMode) { onQuote?.invoke() },
                        maxLines = 2,
                        style = TextStyle(
                            color = conversationMuted,
                            fontSize = 13.sp
                        )
                    )
                }

                Spacer(Modifier.height(6.dp))
            }

            val poll = message.extras.poll?.takeUnless { message.removed }
            if (poll != null) PollCard(chat, message.id, poll, catalog, onReact != null)
            val sticker = message.extras.sticker?.takeUnless { message.removed }
            if (sticker != null) StickerImage(sticker, Modifier.size(154.dp))
            val showAttachments =
                !message.removed &&
                    sticker == null && poll == null && message.attachments.isNotEmpty()

            if (showAttachments) {

                ConversationAttachments(
                    attachments = message.attachments,
                    fileTransfers = fileTransfers,
                    onFileAction = onFileAction
                )

                if (!message.text.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                }
            }

            val content = when {
                message.removed ->
                    "Сообщение удалено"

                !message.text.isNullOrBlank() ->
                    message.text

                showAttachments || sticker != null || poll != null ->
                    null

                message.hasAttachments ->
                    "Вложение"

                message.link?.kind ==
                    mica.network.MessageLinkKind.Forward ->
                    "Содержимое пересылки недоступно"

                else ->
                    "Сообщение без текста"
            }

            val inlineTime = !message.removed && !message.edited && !message.text.isNullOrBlank() &&
                message.text.length <= 19 && '\n' !in message.text && message.extras.marks.isEmpty() &&
                message.extras.reactions.counts.isEmpty() && !message.hasAttachments && message.link == null
            if (inlineTime) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f, fill = false)) { RichMessage(message.text.orEmpty(), emptyList(), !selectionMode) }
                    MessageStamp(message, Modifier.padding(start = 9.dp))
                }
            } else if (content != null) {
                if (!message.removed && !message.text.isNullOrBlank()) {
                    RichMessage(content, message.extras.marks, !selectionMode)
                } else {
                    BasicText(content, style = TextStyle(color = if (message.removed) conversationMuted else conversationInk,
                        fontSize = 16.sp, lineHeight = 22.sp))
                }
            }

            if (
                !message.removed &&
                message.hasAttachments &&
                !showAttachments && sticker == null && poll == null &&
                !message.text.isNullOrBlank()
            ) {
                Spacer(Modifier.height(5.dp))

                BasicText(
                    "Вложение",
                    style = TextStyle(
                        color = conversationGold,
                        fontSize = 13.sp
                    )
                )
            }

            if (!message.removed && !selectionMode) ReactionBar(message.extras.reactions, onReact, onDetails)
            if (!inlineTime) MessageStamp(message, Modifier.align(Alignment.End).padding(top = 2.dp))
        }
    }
}

@Composable
private fun MessageStamp(message: ConversationMessage, modifier: Modifier) {
    val time = remember(message.time) { conversationTime(message.time) }
    if (time.isBlank()) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(if (message.edited && !message.removed) "изменено · $time" else time,
            style = TextStyle(color = if (message.outgoing) Color(0xFFD5B886) else conversationMuted, fontSize = 11.sp))
        if (message.outgoing && !message.removed) MessageAcceptedIndicator()
    }
}

private fun conversationTime(timestamp: Long?): String {
    if (timestamp == null || timestamp <= 0) return ""

    return runCatching {
        Instant.ofEpochMilli(timestamp)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm"))
    }.getOrDefault("")
}

@Composable
private fun HistoryLoadingIndicator() {
    val transition =
        androidx.compose.animation.core.rememberInfiniteTransition(
            label = "history-loading"
        )

    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec =
            androidx.compose.animation.core.infiniteRepeatable(
                animation =
                    androidx.compose.animation.core.tween(
                        durationMillis = 850,
                        easing =
                            androidx.compose.animation.core.LinearEasing
                    )
            ),
        label = "history-angle"
    )

    Canvas(Modifier.size(19.dp)) {
        drawArc(
            color = conversationGold,
            startAngle = angle,
            sweepAngle = 260f,
            useCenter = false,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MessageComposer(
    text: String,
    chat: Chat,
    members: Map<String, String>,
    onOptions: (mica.network.Delivery) -> Unit,
    draftKey: Pair<String, String?>,
    input: MutableState<TextFieldValue>,
    marks: List<TextMark>,
    onMarks: (List<TextMark>) -> Unit,
    catalog: MessageCatalog,
    recent: List<Sticker>,
    onSendSticker: (Sticker) -> Unit,
    stickersAllowed: Boolean,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onOpenAttachments: () -> Unit,
    attachmentEnabled: Boolean,
    sendingEnabled: Boolean,
    sending: Boolean
) {
    var field by input
    val value = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    SideEffect { if (field.text != text) field = value }
    var picker by remember(draftKey) { mutableStateOf(false) }
    var deliveryOpen by remember(draftKey) { mutableStateOf(false) }
    if (deliveryOpen) DeliveryDialog(onOptions) { deliveryOpen = false }
    if (!sending && members.isNotEmpty() && value.selection.collapsed) {
        val cursor = value.selection.start
        val prefix = text.take(cursor)
        val at = prefix.lastIndexOf('@')
        if (at >= 0 && (at == 0 || prefix[at - 1].isWhitespace()) && cursor - at <= 48 &&
            prefix.substring(at).none(Char::isWhitespace)) {
            MentionSuggestions(members, catalog, prefix.substring(at + 1)) { id, name ->
                val mention = "@" + name.take(100)
                val next = text.replaceRange(at, cursor, "$mention ")
                if (next.length <= 4096 && marks.size < 128) {
                    field = TextFieldValue(next, TextRange(at + mention.length + 1))
                    onTextChange(next)
                    onMarks(adjustMarks(text, next, marks) + TextMark("USER_MENTION", at, mention.length, entityId = id.toLongOrNull()))
                }
            }
        }
    }
    if (picker) StickerPicker(catalog, chat, recent, null, stickersAllowed && attachmentEnabled,
        insert = { emoji ->
            val start = value.selection.min
            val next = text.replaceRange(start, value.selection.max, emoji)
            if (next.length <= 4096) {
                field = TextFieldValue(next, TextRange(start + emoji.length))
                onTextChange(next)
            }
            picker = false
        }, send = { picker = false; onSendSticker(it) }, dismiss = { picker = false })
    val canSend = sendingEnabled
    val sendColor by animateColorAsState(if (canSend) conversationGold else Color(0xFF29292B),
        tween(180), label = "Send color")
    val scale by animateFloatAsState(if (canSend) 1f else .91f, tween(160), label = "Send scale")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(conversationBackground)
            .padding(
                horizontal = 10.dp,
                vertical = 8.dp
            ),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AttachmentButton(
            modifier = Modifier.padding(bottom = 2.dp),
            enabled = attachmentEnabled,
            onClick = onOpenAttachments
        )

        if (!sending) SmileButton { picker = true }
        BasicTextField(
            value = value,
            onValueChange = {
                if (it.text.length <= 4096) {
                    field = it
                    if (it.text != text) onTextChange(it.text)
                }
            },
            visualTransformation = androidx.compose.ui.text.input.VisualTransformation {
                androidx.compose.ui.text.input.TransformedText(styledMessage(it.text, marks),
                    androidx.compose.ui.text.input.OffsetMapping.Identity)
            },
            readOnly = sending,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp, max = 148.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF242424))
                .border(
                    1.dp,
                    Color(0xFF39332C),
                    RoundedCornerShape(24.dp)
                ),
            textStyle = TextStyle(
                color = conversationInk,
                fontSize = 16.sp,
                lineHeight = 22.sp
            ),
            cursorBrush = SolidColor(conversationGold),
            singleLine = false,
            maxLines = 6,
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Default
            ),
            decorationBox = { field ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = 17.dp,
                            vertical = 13.dp
                        ),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (text.isEmpty()) {
                        BasicText(
                            "Сообщение",
                            style = TextStyle(
                                color = conversationMuted,
                                fontSize = 16.sp
                            )
                        )
                    }

                    field()
                }
            }
        )

        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .background(sendColor, CircleShape)
                .semantics {
                    contentDescription = "Отправить сообщение"
                }
                .combinedClickable(
                    enabled = canSend,
                    role = Role.Button,
                    onLongClickLabel = "Параметры отправки",
                    onLongClick = if (draftKey.second == null) {{ deliveryOpen = true }} else null,
                    onClick = onSend
                ),
            contentAlignment = Alignment.Center
        ) {
            if (sending) {
                HistoryLoadingIndicator()
            } else Canvas(Modifier.size(23.dp)) {
                val arrow = Path().apply {
                    moveTo(
                        size.width * 0.08f,
                        size.height * 0.12f
                    )
                    lineTo(
                        size.width * 0.94f,
                        size.height * 0.50f
                    )
                    lineTo(
                        size.width * 0.08f,
                        size.height * 0.88f
                    )
                    lineTo(
                        size.width * 0.28f,
                        size.height * 0.50f
                    )
                    close()
                }

                drawPath(
                    path = arrow,
                    color = if (canSend)
                        Color(0xFF251B10)
                    else
                        Color(0xFF80715E)
                )
            }
        }
    }
}

private fun messageDay(
    timestamp: Long?
): LocalDate? {
    if (timestamp == null || timestamp <= 0) {
        return null
    }

    return runCatching {
        Instant.ofEpochMilli(timestamp)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
    }.getOrNull()
}

private fun conversationDateLabel(
    day: LocalDate
): String {
    val today = LocalDate.now()

    return when {
        day == today -> "Сегодня"

        day == today.minusDays(1) -> "Вчера"

        day.year == today.year -> {
            day.format(
                DateTimeFormatter.ofPattern(
                    "d MMMM",
                    Locale.forLanguageTag("ru-RU")
                )
            )
        }

        else -> {
            day.format(
                DateTimeFormatter.ofPattern(
                    "d MMMM yyyy",
                    Locale.forLanguageTag("ru-RU")
                )
            ) + " г."
        }
    }
}

@Composable
private fun ConversationDateSeparator(
    day: LocalDate
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                top = 10.dp,
                bottom = 12.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF292622))
                .padding(
                    horizontal = 14.dp,
                    vertical = 5.dp
                )
        ) {
            BasicText(
                text = conversationDateLabel(day),
                style = TextStyle(
                    color = conversationMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }
    }
}

@Composable
private fun MessageAcceptedIndicator() {
    Canvas(
        Modifier
            .size(14.dp, 12.dp)
            .semantics {
                contentDescription = "Отправлено"
            }
    ) {
        val stroke = 1.6.dp.toPx()

        drawLine(
            color = conversationGold,
            start = Offset(
                size.width * 0.12f,
                size.height * 0.52f
            ),
            end = Offset(
                size.width * 0.40f,
                size.height * 0.80f
            ),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )

        drawLine(
            color = conversationGold,
            start = Offset(
                size.width * 0.40f,
                size.height * 0.80f
            ),
            end = Offset(
                size.width * 0.90f,
                size.height * 0.18f
            ),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}