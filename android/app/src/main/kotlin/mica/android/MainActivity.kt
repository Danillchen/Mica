package mica.android

import android.os.Bundle
import androidx.activity.result.PickVisualMediaRequest
import android.content.Intent
import android.app.Activity
import android.widget.Toast
import android.webkit.MimeTypeMap
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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

    private var galleryPermissionPending = false
    private val galleryAccessRevision = kotlinx.coroutines.flow.MutableStateFlow(0)

    private val galleryAccessFlow =
        kotlinx.coroutines.flow.MutableStateFlow(
            GalleryAccess.Denied
        )

    internal val galleryAccess:
        kotlinx.coroutines.flow.StateFlow<GalleryAccess>
        get() = galleryAccessFlow

    private val galleryPermissionsLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {

            galleryPermissionPending = false

            refreshGalleryAccess()
            galleryAccessRevision.value++

            NetDiagnostics.write(
                "GALLERY_PERMISSION RESULT " +
                    "access=${galleryAccessFlow.value}"
            )
        }

    private fun refreshGalleryAccess() {

        galleryAccessFlow.value =
            GalleryPermissions.current(this)
    }

    internal fun requestGalleryAccess() {

        if (
            galleryPermissionPending ||
            exportingFile ||
            pendingAttachmentChatId != null ||
            attachmentReplacementDialog?.isShowing == true
        ) return

        refreshGalleryAccess()

        if (
            galleryAccessFlow.value ==
                GalleryAccess.Full
        ) return

        galleryPermissionPending = true

        try {

            galleryPermissionsLauncher.launch(
                GalleryPermissions.required()
            )

            NetDiagnostics.write(
                "GALLERY_PERMISSION REQUEST"
            )

        } catch (_: Exception) {

            galleryPermissionPending = false

            refreshGalleryAccess()

            NetDiagnostics.write(
                "GALLERY_PERMISSION FAILED"
            )
        }
    }


    private var pendingAttachmentChatId: String? = null

    private var attachmentReplacementDialog:
        android.app.AlertDialog? = null

    private val outgoingPhotoPicker =
        registerForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(
                OutgoingAttachmentLimits.MAX_ATTACHMENTS
            )
        ) { uris ->

            completeAttachmentSelection(
                uris,
                OutgoingAttachmentType.Photo
            )
        }

    private val outgoingDocumentPicker =
        registerForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments()
        ) { uris ->

            completeAttachmentSelection(
                uris,
                OutgoingAttachmentType.File
            )
        }

    private fun completeAttachmentSelection(
        uris: List<android.net.Uri>,
        type: OutgoingAttachmentType
    ) {

        val chatId = pendingAttachmentChatId

        pendingAttachmentChatId = null
        if (chatId != null && uris.isNotEmpty()) confirmOutgoingSelection(chatId, type, uris)
    }

    private fun confirmOutgoingSelection(
        chatId: String,
        type: OutgoingAttachmentType,
        uris: List<android.net.Uri>
    ) {
        if (model.conversation.value?.chat?.id != chatId || uris.isEmpty()) return
        val existing = model.outgoingAttachments.value[chatId].orEmpty()
        val replacing = requiresAttachmentReplacement(existing.map { it.type }, type)
        if (!replacing) {
            model.prepareOutgoingAttachments(chatId, uris, type)
            return
        }
        if (attachmentReplacementDialog?.isShowing == true) return
        val message = when (type) {
            OutgoingAttachmentType.Photo -> "Заменить выбранные документы фотографиями?"
            OutgoingAttachmentType.File -> "Заменить выбранные фотографии документами?"
        }
        val dialog = android.app.AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Заменить вложения?")
            .setMessage(message)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Заменить") { _, _ ->
                model.prepareOutgoingAttachments(chatId, uris, type, replaceExisting = true)
            }
            .create()
        attachmentReplacementDialog = dialog
        dialog.setOnDismissListener {
            if (attachmentReplacementDialog === dialog) attachmentReplacementDialog = null
        }
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFFF1C67B.toInt())
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFFC7BDB4.toInt())
    }

    private fun selectOutgoingAttachments(chatId: String, type: OutgoingAttachmentType) {
        val existing = model.outgoingAttachments.value[chatId].orEmpty()
        val replacing = requiresAttachmentReplacement(existing.map { it.type }, type)
        if (attachmentSlots(existing.size, replacing) == 0) {
            Toast.makeText(this, "Максимум 10 вложений", Toast.LENGTH_SHORT).show()
            return
        }
        launchOutgoingAttachmentPicker(chatId, type)
    }

    private fun launchOutgoingAttachmentPicker(
        chatId: String,
        type: OutgoingAttachmentType
    ) {

        if (
            galleryPermissionPending ||
            exportingFile ||
            pendingAttachmentChatId != null ||
            model.conversation.value?.chat?.id != chatId
        ) return

        pendingAttachmentChatId = chatId

        try {

            when (type) {

                OutgoingAttachmentType.Photo -> {

                    outgoingPhotoPicker.launch(
                        PickVisualMediaRequest(
                            ActivityResultContracts
                                .PickVisualMedia.ImageOnly
                        )
                    )
                }

                OutgoingAttachmentType.File -> {

                    outgoingDocumentPicker.launch(
                        arrayOf("*/*")
                    )
                }
            }

            NetDiagnostics.write(
                "ATTACHMENT_PICKER OPEN type=$type"
            )

        } catch (_: Exception) {

            pendingAttachmentChatId = null

            NetDiagnostics.write(
                "ATTACHMENT_PICKER FAILED"
            )

            Toast.makeText(
                this,
                "Не удалось открыть проводник",
                Toast.LENGTH_SHORT
            ).show()
        }
    }


    private var pendingFileExport:
        AttachmentFileLoader.DownloadedFile? = null

    private var exportingFile = false

    private val documentExportLauncher =
        registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->

            val source = pendingFileExport
            pendingFileExport = null

            val destination = result.data?.data

            if (
                result.resultCode != Activity.RESULT_OK ||
                destination == null ||
                source == null
            ) {

                exportingFile = false

                NetDiagnostics.write(
                    "FILE_EXPORT CANCELLED"
                )

                return@registerForActivityResult
            }

            lifecycleScope.launch {

                try {

                    withContext(Dispatchers.IO) {

                        val directory = java.io.File(
                            cacheDir,
                            "mica-attachments"
                        ).canonicalFile

                        val file =
                            source.file.canonicalFile

                        check(
                            file.isFile &&
                            file.parentFile == directory &&
                            file.length() == source.size
                        )

                        contentResolver.openOutputStream(
                            destination,
                            "wt"
                        )?.use { output ->

                            file.inputStream().use { input ->

                                val copied = input.copyTo(
                                    output,
                                    64 * 1024
                                )

                                check(
                                    copied == source.size
                                )
                            }

                            output.flush()

                        } ?: error(
                            "Destination unavailable"
                        )
                    }

                    NetDiagnostics.write(
                        "FILE_EXPORT COMPLETE"
                    )

                    Toast.makeText(
                        this@MainActivity,
                        "Файл сохранён",
                        Toast.LENGTH_SHORT
                    ).show()

                } catch (error: CancellationException) {

                    throw error

                } catch (_: Exception) {

                    NetDiagnostics.write(
                        "FILE_EXPORT FAILED"
                    )

                    Toast.makeText(
                        this@MainActivity,
                        "Не удалось сохранить файл",
                        Toast.LENGTH_SHORT
                    ).show()

                } finally {

                    exportingFile = false
                }
            }
        }

    internal fun saveAttachment(
        downloaded:
            AttachmentFileLoader.DownloadedFile
    ) {

        if (
            exportingFile ||
            pendingAttachmentChatId != null ||
            galleryPermissionPending
        ) return

        if (
            !downloaded.file.isFile ||
            downloaded.file.length() !=
                downloaded.size
        ) {

            Toast.makeText(
                this,
                "Файл недоступен",
                Toast.LENGTH_SHORT
            ).show()

            return
        }

        val extension = downloaded.displayName
            .substringAfterLast('.', "")
            .lowercase(java.util.Locale.ROOT)

        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(extension)
            ?: "application/octet-stream"

        val intent = Intent(
            Intent.ACTION_CREATE_DOCUMENT
        ).apply {

            addCategory(Intent.CATEGORY_OPENABLE)

            type = mime

            putExtra(
                Intent.EXTRA_TITLE,
                downloaded.displayName
            )
        }

        MediaCache.documents(this).retain(downloaded.file)
        pendingFileExport = downloaded
        exportingFile = true

        try {

            documentExportLauncher.launch(intent)

            NetDiagnostics.write(
                "FILE_EXPORT PICKER_OPEN"
            )

        } catch (_: Exception) {

            pendingFileExport = null
            exportingFile = false

            NetDiagnostics.write(
                "FILE_EXPORT PICKER_FAILED"
            )

            Toast.makeText(
                this,
                "Не удалось открыть проводник",
                Toast.LENGTH_SHORT
            ).show()
        }
    }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent {
            val screen by model.state.collectAsStateWithLifecycle()
            val conversation by model.conversation.collectAsStateWithLifecycle()
            val mediaAccess by galleryAccess.collectAsStateWithLifecycle()
            val mediaAccessRevision by galleryAccessRevision.collectAsStateWithLifecycle()
            val uploadProgress by model.uploadProgress.collectAsStateWithLifecycle()
            val ghostMode by model.ghostMode.collectAsStateWithLifecycle()

            val outgoingAttachments by
                model.outgoingAttachments
                    .collectAsStateWithLifecycle()

            val preparingAttachmentChats by
                model.preparingAttachmentChats
                    .collectAsStateWithLifecycle()
            val navigationState = rememberSaveableStateHolder()
            if (screen.hasSnapshot && screen.connection != Connection.AuthorizationRequired) {
                val opened = conversation

                var previousConversation by remember {
                    mutableStateOf<ConversationState?>(null)
                }

                SideEffect {
                    if (opened != null) {
                        previousConversation = opened
                    }
                }

                AnimatedContent(
                    targetState = opened != null,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(graphite),
                    transitionSpec = {
                        if (targetState) {
                            (
                                slideInHorizontally(
                                    initialOffsetX = { it * 2 / 3 },
                                    animationSpec = tween(
                                        220,
                                        easing = FastOutSlowInEasing
                                    )
                                ) + fadeIn(tween(180))
                            ).togetherWith(
                                slideOutHorizontally(
                                    targetOffsetX = { -it / 12 },
                                    animationSpec = tween(220)
                                ) + fadeOut(tween(160))
                            )
                        } else {
                            (
                                slideInHorizontally(
                                    initialOffsetX = { -it / 12 },
                                    animationSpec = tween(
                                        220,
                                        easing = FastOutSlowInEasing
                                    )
                                ) + fadeIn(tween(180))
                            ).togetherWith(
                                slideOutHorizontally(
                                    targetOffsetX = { it * 2 / 3 },
                                    animationSpec = tween(220)
                                ) + fadeOut(tween(160))
                            )
                        }
                    },
                    label = "mica-navigation"
                ) { showConversation ->

                    if (showConversation) {
                        val active = opened ?: previousConversation

                        if (active != null) {
                            ConversationScreen(
                                state = active,
                                connection = screen.connection,
                                fileTransfers =
                                    model.fileTransferStates
                                        .collectAsState().value,
                                onBack = model::closeChat,
                                onRetry = model::retryHistory,
                                onLoadOlder = model::loadOlder,
                                onDraftChange = model::updateDraft,
                                onMessageViewed = model::onMessageViewed,
                                onFileDownload = { messageId, attachment ->
                                    if (
                                        opened?.chat?.id ==
                                            active.chat.id
                                    ) {
                                        model.requestFileDownload(
                                            messageId,
                                            attachment,
                                            applicationContext
                                        )
                                    }
                                },
                                ghostMode = ghostMode,
                                screenActive =
                                    opened?.chat?.id == active.chat.id,
                                onAcknowledgeUnconfirmed =
                                    model::acknowledgeUnconfirmed,
                                galleryAccess = mediaAccess,
                                galleryAccessRevision = mediaAccessRevision,
                                onGalleryPermission = ::requestGalleryAccess,
                                onSelectPhotos = { uris ->
                                    confirmOutgoingSelection(active.chat.id, OutgoingAttachmentType.Photo, uris)
                                },
                                onSelectAttachment = { type ->

                                    if (
                                        opened?.chat?.id ==
                                            active.chat.id
                                    ) {
                                        selectOutgoingAttachments(
                                            chatId = active.chat.id,
                                            type = type
                                        )
                                    }
                                },
                                outgoingAttachments =
                                    outgoingAttachments[
                                        active.chat.id
                                    ].orEmpty(),

                                preparingAttachments =
                                    active.chat.id in
                                        preparingAttachmentChats,

                                onRemoveAttachment = { attachmentId ->

                                    if (
                                        opened?.chat?.id ==
                                            active.chat.id
                                    ) {

                                        model.removeOutgoingAttachment(
                                            chatId = active.chat.id,
                                            attachmentId = attachmentId
                                        )
                                    }
                                },

                                uploadProgress = uploadProgress[active.chat.id],
                                onCancelUpload = model::cancelUpload,
                                destinationChats = screen.chats,
                                onReply = model::beginReply,
                                onEdit = model::beginEdit,
                                onCancelMode = model::cancelMessageMode,
                                onDeleteMessages = model::deleteMessages,
                                onForwardMessages = model::forwardMessages,
                                catalog = model.messageCatalog,
                                onReact = model::react,
                                onSendSticker = model::sendSticker,
                                onMarks = model::updateMarks,
                                onPin = model::pinMessage,
                                onOptions = model::sendWithOptions,
                                onPoll = model::sendPoll,
                                onSend = model::sendCurrentMessage
                            )
                        }
                    } else {
                        navigationState.SaveableStateProvider("chat-list") {
                            MicaScreen(
                                screen,
                                model::reset,
                                model::openChat
                            )
                        }
                    }
                }

                LaunchedEffect(opened?.chat?.id) {
                    if (opened == null) {
                        kotlinx.coroutines.delay(300)

                        if (model.conversation.value == null) {
                            previousConversation = null
                        }
                    }
                }
            } else {
                AuthorizationScreen(screen, model::submit, model::retry, model::reset)
            }
        }
    }

    override fun onResume() {

        super.onResume()

        refreshGalleryAccess()
        galleryAccessRevision.value++
    }

    override fun onStart() {
        super.onStart()
        model.start()
    }

    override fun onStop() {

        if (!isChangingConfigurations) {

            if (exportingFile) {

                NetDiagnostics.write(
                    "LIFECYCLE STOP_DEFERRED FILE_EXPORT"
                )

            } else if (pendingAttachmentChatId != null) {

                NetDiagnostics.write(
                    "LIFECYCLE STOP_DEFERRED ATTACHMENT_PICKER"
                )

            } else if (galleryPermissionPending) {

                NetDiagnostics.write(
                    "LIFECYCLE STOP_DEFERRED GALLERY_PERMISSION"
                )

            } else {

                model.stop()
            }
        }

        super.onStop()
    }
}

private val gold = Color(0xFFF1C67B)
private val ink = Color(0xFFF3EFEB)
private val soft = Color(0xFFC7BDB4)
private val cardShape = RoundedCornerShape(17.dp)
private val surface = Brush.linearGradient(listOf(Color(0xFF302B24), Color(0xFF171717), Color(0xFF24211D)))
private val border = Brush.linearGradient(listOf(Color(0xFF514537), Color(0xFF2D2924), Color(0xFF40382D)))
private val graphite = Color(0xFF121212)

private enum class Glyph { Clear, Search, Pin, Compose, Menu }

@Composable
private fun Label(text: String, size: Int, color: Color = ink, weight: FontWeight = FontWeight.Normal,
                  modifier: Modifier = Modifier) {
    BasicText(text, modifier, style = TextStyle(color, size.sp, weight),
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun MicaScreen(
    screen: ChatScreen,
    reset: () -> Unit,
    openChat: (Chat) -> Unit
) {
    val context = LocalContext.current.applicationContext
    var query by rememberSaveable { mutableStateOf("") }
    val fullListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    val listState = if (query.isBlank()) fullListState else searchListState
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

    var menu by rememberSaveable { mutableStateOf(false) }
    var compose by rememberSaveable { mutableStateOf(false) }
    var cacheDialog by rememberSaveable { mutableStateOf(false) }
    var cacheBytes by remember { mutableStateOf<Long?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    var cacheNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(cacheDialog) {
        if (cacheDialog) {
            cacheBytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { MediaCache.size(context) }.getOrNull()
            }
        }
    }
    Box(Modifier.fillMaxSize().background(graphite)) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(androidx.compose.ui.res.stringResource(R.string.app_name), 27, weight = FontWeight.SemiBold)
                    if (screen.connection != Connection.Ready) Label(screen.connection.title, 12, soft)
                }
                Box(Modifier.size(42.dp).clip(CircleShape)
                    .semantics { contentDescription = "Меню" }.clickable(role = Role.Button) { menu = true },
                    contentAlignment = Alignment.Center) { Icon(Glyph.Menu, Modifier.size(22.dp), ink) }
            }
            BasicTextField(
                value = query,
                onValueChange = {
                    query = it
                    pinTarget = null
                    if (it.isNotBlank()) searchListState.requestScrollToItem(0)
                },
                singleLine = true,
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
                        if (query.isNotEmpty()) {
                            Box(Modifier.size(48.dp).clip(CircleShape)
                                .semantics { contentDescription = "Очистить поиск" }
                                .clickable(role = Role.Button) { query = ""; pinTarget = null },
                                contentAlignment = Alignment.Center) {
                                Icon(Glyph.Clear, Modifier.size(20.dp), soft)
                            }
                        }
                    }
                }
            )
            Spacer(Modifier.height(12.dp))
            val orderedChats = remember(screen.chats, pinnedIds) {
                orderLocalChats(screen.chats, pinnedIds)
            }
            val chats = remember(orderedChats, query) { orderedChats.matching(query) }
            if (chats.isEmpty() && query.isNotBlank()) Label("Чаты не найдены", 15, soft)
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 100.dp)) {
                items(chats, key = Chat::id) { chat ->
                    ChatCard(
                        modifier = if (draggedId != null || query.isNotBlank()) Modifier else Modifier.animateItem(
                            fadeInSpec = tween(150), placementSpec = tween(220), fadeOutSpec = tween(100)),
                        chat = chat,
                        open = { openChat(chat) },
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


    when {
        menu -> DemoDialog("Локальная сессия", "Управление данными на этом устройстве.",
            dismissed = { menu = false }, pin = reset, pinTitle = "Сбросить сессию",
            extra = { menu = false; cacheNotice = null; cacheDialog = true }, extraTitle = "Кеш приложения")
        cacheDialog -> DemoDialog("Кеш приложения",
            cacheNotice ?: cacheBytes?.let { "На диске: " + android.text.format.Formatter.formatFileSize(context, it) }
                ?: "Определение размера…",
            dismissed = { cacheDialog = false },
            extra = if (clearingCache) null else ({
                clearingCache = true
                scope.launch {
                    val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { MediaCache.clear(context) }.getOrDefault(false) to
                            runCatching { MediaCache.size(context) }.getOrNull()
                    }
                    clearingCache = false
                    cacheBytes = result.second
                    val size = result.second?.let { android.text.format.Formatter.formatFileSize(context, it) }
                    cacheNotice = (if (result.first) "Кеш очищен." else "Часть файлов осталась в кеше.") +
                        (size?.let { " На диске: $it." } ?: "")
                }
            }), extraTitle = "Очистить кеш")
        compose -> DemoDialog("Новый чат", "Создание чата пока недоступно.", dismissed = { compose = false })


    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun ChatCard(
    modifier: Modifier,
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
        modifier.fillMaxWidth()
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
                .background(if (dragging) Color(0xFF393027) else if (chat.pinned) Color(0xFF26231F) else Color(0xFF1C1C1D))
                .border(
                    if (dragging) 1.5.dp else 0.dp,
                    SolidColor(if (dragging) gold else Color.Transparent),
                    cardShape
                )
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(53.dp)
                    .clip(CircleShape)
                    .background(avatarBrush(chat.id)),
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
                    weight = FontWeight.Medium
                )

                chat.preview?.let {
                    Label(it, 13, soft)
                }
            }

            Column(
                Modifier
                    .width(64.dp)
                    .height(47.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Label(chat.time, 12, if ((chat.unread ?: 0) > 0) gold else soft)

                Row(
                    modifier = Modifier.height(24.dp),
                    horizontalArrangement =
                        Arrangement.spacedBy(7.dp),
                    verticalAlignment =
                        Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if ((chat.unread ?: 0) > 0) {
                            Box(
                                Modifier.matchParentSize()
                                    .background(gold, CircleShape),
                                contentAlignment =
                                    Alignment.Center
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
                        .semantics { contentDescription = chat.title }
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
                    .semantics { contentDescription = chat.title }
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
                       pin: (() -> Unit)? = null, pinTitle: String = "",
                       extra: (() -> Unit)? = null, extraTitle: String = "") {
    Dialog(onDismissRequest = dismissed) {
        Column(Modifier.fillMaxWidth().clip(cardShape).background(Color(0xFF211C18)).border(1.dp, border, cardShape).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Label(title, 21)
            BasicText(message, style = TextStyle(soft, 15.sp))
            if (extra != null) Label(extraTitle, 15, gold, modifier = Modifier.clickable(onClick = extra).padding(vertical = 5.dp))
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
            Glyph.Clear -> {
                line(.2f, .2f, .8f, .8f)
                line(.2f, .8f, .8f, .2f)
            }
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
