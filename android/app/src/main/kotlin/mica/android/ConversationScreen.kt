package mica.android

import mica.network.ChatAttachment

import androidx.activity.compose.BackHandler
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
private val incomingSurface = Color(0xFF242424)
private val outgoingSurface = Color(0xFF3A3023)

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
    onSend: () -> Unit
) {
    var details by remember(state.chat.id) { mutableStateOf<ConversationMessage?>(null) }
    val canReact = screenActive && connection == Connection.Ready && state.chat.canWriteMessages()
    details?.let { ReactionDetails(catalog, state.chat, it) { details = null } }
    var sheetOpen by rememberSaveable(state.chat.id) { mutableStateOf(false) }
    var menuId by remember(state.chat.id) { mutableStateOf<String?>(null) }
    var selectedIds by remember(state.chat.id) { mutableStateOf(emptySet<String>()) }
    var forward by remember(state.chat.id) { mutableStateOf(emptyList<ConversationMessage>()) }
    var deleting by remember(state.chat.id) { mutableStateOf(emptyList<ConversationMessage>()) }
    val context = LocalContext.current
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
                .imePadding()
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

                    Spacer(Modifier.width(10.dp))

                    BasicText(
                        text = state.chat.title,
                        modifier = Modifier.weight(1f),
                        style = TextStyle(
                            color = conversationInk,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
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
                                        Modifier.fillMaxWidth()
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
                                message = message,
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
                    draftKey = state.chat.id to state.editing?.id,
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
        val gesture = if (onSwipeReply == null) Modifier else Modifier.pointerInput(message.id, onSwipeReply) {
            var distance = 0f
            detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                if (distance > 56.dp.toPx()) onSwipeReply()
            }) { change, amount ->
                distance += amount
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
                .fillMaxWidth(if (selectionMode) 0.76f else 0.80f)
                .then(gesture)
                .then(actions)
                .background(
                    if (selected) Color(0xFF4E3C28) else if (outgoing) outgoingSurface
                    else incomingSurface,
                    shape
                )
                .border(
                    1.dp,
                    if (outgoing) Color(0xFF51402C)
                    else Color(0xFF303030),
                    shape
                )
                .padding(
                    horizontal = 12.dp,
                    vertical = 9.dp
                )
        ) {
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

            val sticker = message.extras.sticker?.takeUnless { message.removed }
            if (sticker != null) StickerImage(sticker, Modifier.size(154.dp))
            val showAttachments =
                !message.removed &&
                    sticker == null && message.attachments.isNotEmpty()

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

                showAttachments || sticker != null ->
                    null

                message.hasAttachments ->
                    "Вложение"

                message.link?.kind ==
                    mica.network.MessageLinkKind.Forward ->
                    "Содержимое пересылки недоступно"

                else ->
                    "Сообщение без текста"
            }

            if (content != null) {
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
                !showAttachments && sticker == null &&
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
            val time = conversationTime(message.time)

            if (time.isNotBlank()) {
                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(5.dp)
                ) {
                    BasicText(
                        if (message.edited && !message.removed) "изменено · $time" else time,
                        style = TextStyle(
                            color = conversationMuted,
                            fontSize = 11.sp
                        )
                    )

                    if (message.outgoing && !message.removed) {
                        MessageAcceptedIndicator()
                    }
                }
            }
        }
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

@Composable
private fun MessageComposer(
    text: String,
    draftKey: Pair<String, String?>,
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
    var field by remember(draftKey) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val value = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    SideEffect { if (field.text != text) field = value }
    var picker by remember(draftKey) { mutableStateOf(false) }
    if (picker) StickerPicker(catalog, recent, null, stickersAllowed && attachmentEnabled,
        insert = { emoji ->
            val start = value.selection.min
            val next = text.replaceRange(start, value.selection.max, emoji)
            if (next.length <= 4096) {
                field = TextFieldValue(next, TextRange(start + emoji.length))
                onTextChange(next)
            }
            picker = false
        }, send = { picker = false; onSendSticker(it) }, dismiss = { picker = false })
    if (!sending) FormatBar(value, marks, onMarks)
    val canSend = sendingEnabled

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

        if (!sending) FeatureButton("☺", hint = "Эмодзи и стикеры") { picker = true }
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
                .background(
                    if (canSend)
                        Color(0xFF604828)
                    else
                        Color(0xFF292622)
                )
                .border(
                    1.dp,
                    if (canSend)
                        conversationGold
                    else
                        Color(0xFF41372C),
                    CircleShape
                )
                .semantics {
                    contentDescription = "Отправить сообщение"
                }
                .clickable(
                    enabled = canSend,
                    role = Role.Button,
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
                        conversationGold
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