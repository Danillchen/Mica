package mica.android

import mica.network.ChatAttachment

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import mica.network.Sticker
import mica.network.TextMark
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.ZoneId

private class DirectStickerPicker(val packId: Long, val fieldAtMenuOpen: TextFieldValue?)
private val deliveryDialogProcessId = java.util.UUID.randomUUID().toString()

@Composable
internal fun ConversationScreen(
    state: ConversationState,
    deliveryAccountId: String?,
    deliveryConversationInstance: Long,
    connection: Connection,
    fileTransfers: Map<ChatsViewModel.FileTransferKey, ChatsViewModel.FileTransfer>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onLoadOlder: () -> Unit,
    onDraftChange: (String, ComposerEditHint?) -> Unit,
    onInsertEmoji: (ConversationComposerScope, String, ComposerEmojiInsertion.Applied) -> Boolean,
    onMessageViewed: (String, String) -> Unit,
    onFileDownload: (String, ChatAttachment.File) -> Unit,
    ghostMode: Boolean,
    deletedMessagePreviews: Map<String, ArchivedDeletedMessage>,
    onArchivedAttachment: (String, ArchivedDeletedAttachment) -> Unit,
    screenActive: Boolean,
    onAcknowledgeUnconfirmed: () -> Unit,
    galleryAccess: GalleryAccess,
    galleryAccessRevision: Int,
    attachmentGallery: AttachmentGalleryViewModel,
    onGalleryPermission: () -> Unit,
    onSelectAttachment: (OutgoingAttachmentType) -> Unit,
    onSelectPhotos: (List<android.net.Uri>) -> Unit,
    outgoingAttachments: List<OutgoingAttachment>,
    onVoiceReady: (VoiceDraft) -> Boolean,
    onRemoveAttachment: (String) -> Unit,
    preparingAttachments: Boolean,
    uploadProgress: ChatsViewModel.UploadProgress?,
    onCancelUpload: () -> Unit,
    destinationChats: List<Chat>,
    onReply: (ConversationMessage) -> Unit,
    onEdit: (ConversationMessage) -> Unit,
    onCancelMode: () -> Unit,
    deleteScope: ConversationDeleteScope?,
    onDeleteMessages: (ConfirmedConversationDelete) -> Unit,
    forwardScope: ForwardSourceScope?,
    onForwardMessages: (ForwardSourceScope, Set<String>, String, Boolean) -> ForwardSubmission?,
    catalog: MessageCatalog,
    pendingReactionIds: Set<String>,
    onReact: (String, String) -> Boolean,
    onSendSticker: (Sticker) -> Unit,
    onMarks: (List<TextMark>) -> Unit,
    onPin: (MessagePinIntent, Boolean) -> Unit,
    onOptions: (mica.network.Delivery) -> Unit,
    pollSubmission: PollSubmission,
    pollDraftAvailable: Boolean,
    pollDraft: PollDraft,
    currentPollDraft: () -> PollDraft?,
    onUpdatePollDraft: ((PollDraft) -> PollDraft) -> PollDraft?,
    onDiscardPollDraft: () -> Boolean,
    onPoll: (PollDraft, mica.protocol.Value.Object) -> Unit,
    onClearPollSubmission: () -> Unit,
    onSend: () -> Unit
) {
    var details by remember(state.chat.id) { mutableStateOf<ConversationMessage?>(null) }
    var tools by remember(state.chat.id) { mutableStateOf(false) }
    var auxiliaryLookup by remember(state.chat.id) { mutableStateOf<String?>(null) }
    val localSearchState = key(state.chat.id) {
        val chatId = state.chat.id
        val saver = remember(chatId) {
            listSaver<LocalMessageSearch, String>(
                save = { it.saveForChat(chatId) },
                restore = { LocalMessageSearch.restoreForChat(chatId, it) }
            )
        }
        rememberSaveable(stateSaver = saver) { mutableStateOf(LocalMessageSearch.Closed) }
    }
    var localSearch by localSearchState
    fun openAuxiliaryLookup(pane: String) {
        localSearch = LocalMessageSearch.Closed
        auxiliaryLookup = pane
    }
    val pollEditorState = key(state.chat.id) { rememberSaveable { mutableStateOf(false) } }
    var pollEditor by pollEditorState
    var pendingPin by remember(state.chat.id) { mutableStateOf<MessagePinIntent?>(null) }
    val draftKey = state.composerScope(deliveryConversationInstance)
    var menuField by remember(draftKey) { mutableStateOf<TextFieldValue?>(null) }
    var directStickerPicker by remember(draftKey) { mutableStateOf<DirectStickerPicker?>(null) }
    val canReact = screenActive && connection == Connection.Ready && state.chat.canWriteMessages()
    val galleryOpening = attachmentGallery.stateFor(state.chat.id).takeIf { screenActive }
    val sheetOpen = galleryOpening != null
    var textSelection by remember(state.chat.id) { mutableStateOf<String?>(null) }
    var menuAnchor by remember(state.chat.id, deliveryAccountId, deliveryConversationInstance) {
        mutableStateOf<MessageMenuAnchor?>(null)
    }
    val menuId = menuAnchor?.id
    var selectedIds by remember(state.chat.id) { mutableStateOf(emptySet<String>()) }
    var pendingForward by remember(state.chat.id) { mutableStateOf<ForwardMessagePrompt?>(null) }
    val displayedForwardSource = ForwardSourceScope(state.chat.id, deliveryConversationInstance, deliveryAccountId)
    val latestForwardScope by rememberUpdatedState(forwardScope)
    fun openForward(ids: Set<String>) {
        val source = forwardScope ?: return
        if (screenActive && latestForwardScope == source) pendingForward = ForwardMessagePrompt.open(source, ids)
    }
    fun dismissForward(prompt: ForwardMessagePrompt) {
        if (pendingForward === prompt) pendingForward = null
    }
    var pendingDelete by remember(state.chat.id) { mutableStateOf<ConversationDeletePrompt?>(null) }
    val latestDeleteScope by rememberUpdatedState(deleteScope)
    val latestDeleteAction by rememberUpdatedState(onDeleteMessages)
    fun openDelete(ids: List<String>) {
        val scope = deleteScope ?: return
        if (scope == latestDeleteScope) pendingDelete = ConversationDeletePrompt.open(scope, ids)
    }
    fun dismissDelete(prompt: ConversationDeletePrompt) {
        if (pendingDelete === prompt) pendingDelete = null
    }
    val archivedForChat = remember(state.chat.id, deletedMessagePreviews) {
        deletedMessagePreviews.filter { (id, archive) -> id == archive.messageId && archive.chatId == state.chat.id }
    }
    val canonicalPresentation = remember(state.messages, archivedForChat) {
        redactCanonicalArchiveMatches(state.messages, archivedForChat.keys, ConversationMessage::id) {
            deletedTombstone(it.id, it.time)
        }
    }
    val lookupState = remember(state, canonicalPresentation) {
        if (canonicalPresentation === state.messages) state else state.copy(messages = canonicalPresentation)
    }
    val archivedMode = state.editing?.id in archivedForChat || state.reply?.id in archivedForChat
    LaunchedEffect(state.chat.id, screenActive, archivedMode, state.sending) {
        if (screenActive && archivedMode && !state.sending) onCancelMode()
    }
    LaunchedEffect(archivedForChat, details?.id, auxiliaryLookup) {
        if (details?.id in archivedForChat) details = null
        if (auxiliaryLookup in archivedForChat) auxiliaryLookup = null
    }
    val pinId = state.chat.pinnedMessage?.id
    val validatePin by rememberUpdatedState<(MessagePinIntent) -> Boolean>({ intent ->
        screenActive && intent.targetId !in archivedForChat &&
            intent.resolve(state.chat.id, pinId, canonicalPresentation, ConversationMessage::id,
                ConversationMessage::removed) != null
    })
    val requestedPin = pendingPin
    val visiblePin = requestedPin?.takeIf(validatePin)
    if (requestedPin != null && visiblePin == null) SideEffect {
        if (pendingPin === requestedPin) pendingPin = null
    }
    val canConfirmPin by rememberUpdatedState(canReact)
    val latestPinAction by rememberUpdatedState(onPin)
    fun openPin(intent: MessagePinIntent) {
        if (canConfirmPin && validatePin(intent)) pendingPin = intent
    }
    fun closePin(intent: MessagePinIntent) {
        if (pendingPin === intent) pendingPin = null
    }
    fun confirmPin(intent: MessagePinIntent, notify: Boolean) {
        if (pendingPin !== intent) return
        closePin(intent)
        if (canConfirmPin && validatePin(intent)) latestPinAction(intent, notify)
    }
    val context = LocalContext.current
    val player = rememberChatPlayer(state.chat, catalog, screenActive)
    LaunchedEffect(player, canonicalPresentation) { player.reconcile(canonicalPresentation) }
    VideoOverlay(player)
    // The edit field must not replace the ordinary draft's live cursor or selection.
    val draftInput = rememberSaveable(state.chat.id, stateSaver = TextFieldValue.Saver) {
        val draft = if (state.editing == null) state.draft else ""
        mutableStateOf(TextFieldValue(draft, TextRange(draft.length)))
    }
    val editInput = state.editing?.let {
        key(draftKey) {
            rememberSaveable(stateSaver = TextFieldValue.Saver) {
                mutableStateOf(TextFieldValue(state.draft, TextRange(state.draft.length)))
            }
        }
    }
    if (editInput != null) {
        SideEffect {
            // The previous IME composing session is over, but its final text and selection still matter.
            val saved = draftInput.value
            if (saved.composition != null) draftInput.value = saved.copy(composition = null)
        }
    }
    val input = editInput ?: draftInput
    val timelineReady = state.status == ConversationStatus.Ready
    val textComposerKind = state.chat.kind in setOf(mica.network.ChatKind.DIALOG, mica.network.ChatKind.GROUP)
    val voiceItem = outgoingAttachments.singleOrNull()?.takeIf { it.recording != null }
    val insertEmojiForCurrentDraft by rememberUpdatedState<
        (ConversationComposerScope, TextFieldValue?, String) -> ComposerEmojiInsertion
    >(
        { openedFor, savedField, emoji ->
            if (openedFor != draftKey || !screenActive || !timelineReady || !textComposerKind ||
                archivedMode || state.sending || (voiceItem != null && state.editing == null)) {
                ComposerEmojiInsertion.DraftUnavailable
            } else {
                val liveField = input.value
                val field = savedField ?: liveField
                val insertion = if (field.text != liveField.text) ComposerEmojiInsertion.DraftUnavailable
                else insertComposerEmoji(state.draft, field.text, field.selection.start, field.selection.end, emoji)
                if (insertion is ComposerEmojiInsertion.Applied) {
                    // The view model rechecks the exact draft before updating the text and its marks.
                    if (onInsertEmoji(openedFor, state.draft, insertion)) {
                        input.value = TextFieldValue(insertion.text, TextRange(insertion.cursor))
                        insertion
                    } else ComposerEmojiInsertion.DraftUnavailable
                } else insertion
            }
        }
    )
    val confirmsMissingMessages = timelineReady && !state.refreshing
    val requestedSelection = selectedIds
    val requestedForward = pendingForward
    val requestedForwardIds = requestedForward?.messageIds.orEmpty()
    val requestedDelete = pendingDelete
    val requestedDeleteIds = requestedDelete?.idSet.orEmpty()
    fun resolveSelection(ids: Set<String>) = resolveConversationSelection(
        ids, canonicalPresentation, confirmsMissingMessages, ConversationMessage::id, ConversationMessage::removed
    )
    val selection = remember(canonicalPresentation, requestedSelection, confirmsMissingMessages) { resolveSelection(requestedSelection) }
    val forwardSelection = remember(canonicalPresentation, requestedForwardIds, confirmsMissingMessages) {
        resolveSelection(requestedForwardIds)
    }
    val deleteSelection = remember(canonicalPresentation, requestedDeleteIds, confirmsMissingMessages) {
        resolveSelection(requestedDeleteIds)
    }
    val selected = if (timelineReady && screenActive) selection.visible else emptyList()
    // A fullscreen viewer is a child of the conversation, not of a disposable lazy-list row.
    val photoScope = ConversationPhotoViewerScope(deliveryDialogProcessId, deliveryAccountId, state.chat.id, deliveryConversationInstance)
    val photoSlotState = key(photoScope, screenActive) {
        if (!screenActive || !photoScope.canRestore) remember { mutableStateOf(ConversationPhotoViewerSlot.Empty) }
        else {
            val saver = remember(photoScope) {
                listSaver<ConversationPhotoViewerSlot, String>(
                    save = { it.save(photoScope) }, restore = { ConversationPhotoViewerSlot.restore(photoScope, it) }
                )
            }
            rememberSaveable(stateSaver = saver) { mutableStateOf(ConversationPhotoViewerSlot.Empty) }
        }
    }
    var photoSlot by photoSlotState
    val photoActionsEnabled = screenActive && selected.isEmpty()
    // Local callable references compare equal across recompositions, even when the captured rows
    // have changed. Keep the actual inputs live, including photos arriving after the chat opened.
    val photoHistory = remember(photoScope, photoActionsEnabled, state.status, state.refreshing,
        canonicalPresentation, archivedForChat) {
        ConversationPhotoHistory(
            scope = photoScope, interactive = photoActionsEnabled, ready = timelineReady,
            waiting = state.status == ConversationStatus.Loading || (timelineReady && state.refreshing),
            rows = canonicalPresentation, archivedIds = archivedForChat.keys
        )
    }
    val latestPhotoHistory by rememberUpdatedState(photoHistory)
    val openPhoto: (PhotoAlbumIdentity, Int) -> Unit = remember(photoScope, photoSlotState) {
        { album, index ->
            val next = photoSlot.opening(photoScope, album, index)
            val viewer = next.open
            if (next !== photoSlot && viewer != null &&
                latestPhotoHistory.resolve(viewer) is ConversationPhotoViewerResolution.Show
            ) photoSlot = next
        }
    }
    val requestedPhoto = photoSlot.open
    val photoSave = rememberPhotoSave(photoScope, photoHistory, requestedPhoto)
    val photoResolution = remember(requestedPhoto, photoHistory) {
        requestedPhoto?.let { photoHistory.resolve(it) }
    }
    requestedPhoto?.let { viewer ->
        when (val resolution = photoResolution) {
            ConversationPhotoViewerResolution.Dismiss -> SideEffect { photoSlot = photoSlot.close(viewer) }
            ConversationPhotoViewerResolution.Wait, null -> Unit
            is ConversationPhotoViewerResolution.Show -> key(viewer.scope, viewer.album, viewer.opening) {
                PhotoViewer(resolution.photos, initialIndex = viewer.initialIndex, album = viewer.album,
                    opening = viewer.opening, saving = photoSave.pending != null,
                    onSave = { item -> photoSave.start(viewer.album.messageId, item, viewer) },
                    onCancelSave = photoSave::cancel,
                    onDismiss = { photoSlot = photoSlot.close(viewer) })
            }
        }
    }
    // A confirmation applies to the original set, never silently to a smaller set after a deletion.
    val forwardPane = requestedForward?.takeIf {
        screenActive && it.source == displayedForwardSource
    }
    val deleting = if (timelineReady && screenActive && requestedDelete?.canConfirm(deleteScope) == true)
        deleteSelection.completeActionTargets(requestedDeleteIds).orEmpty()
        else emptyList()
    if (selection.retainedIds != requestedSelection) SideEffect {
        if (selectedIds == requestedSelection && selection.retainedIds != requestedSelection)
            selectedIds = selection.retainedIds
    }
    if (requestedForward != null && requestedForward.source != displayedForwardSource) SideEffect {
        dismissForward(requestedForward)
    }
    if (requestedDelete != null && (requestedDelete.isObsolete(deleteScope) ||
            deleteSelection.retainedIds != requestedDeleteIds)) SideEffect {
        dismissDelete(requestedDelete)
    }
    val selectedRights = remember(state.chat, selected) { selected.map { messageActionRights(state.chat, it) } }
    val activeAnchor = menuAnchor
    val menuMessage = remember(canonicalPresentation, menuId, screenActive, timelineReady) {
        if (screenActive && timelineReady && menuId != null)
            canonicalPresentation.singleOrNull { it.id == menuId && !it.removed } else null
    }
    if (activeAnchor != null && menuMessage == null) SideEffect {
        if (menuAnchor === activeAnchor) { menuAnchor = null; menuField = null }
    }
    val transfers = remember(fileTransfers, state.chat.id) {
        fileTransfers.entries.asSequence().filter { it.key.chatId == state.chat.id }
            .groupBy { it.key.messageId }.mapValues { (_, entries) -> entries.associate { it.key.fileId to it.value } }
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val hasActions = textSelection != null || details != null || directStickerPicker != null ||
        deleting.isNotEmpty() || visiblePin != null
    fun clearActions() {
        textSelection = null
        menuAnchor = null
        details = null
        pendingPin = null
        menuField = null
        directStickerPicker = null
        pendingDelete = null
        tools = false
    }
    fun back() {
        photoSlot.open?.let { viewer ->
            photoSlot = photoSlot.close(viewer)
            // A pending, hidden restore must not consume Back on the underlying conversation.
            if (latestPhotoHistory.resolve(viewer) is ConversationPhotoViewerResolution.Show) return
        }
        if (deleting.isEmpty()) pendingDelete = null
        when {
            sheetOpen -> attachmentGallery.close(state.chat.id)
            hasActions || tools || menuAnchor != null -> clearActions()
            selected.isNotEmpty() -> selectedIds = emptySet()
            state.editing != null || state.reply != null -> onCancelMode()
            else -> onBack()
        }
    }
    BackHandler { back() }
    LaunchedEffect(screenActive) {
        if (!screenActive) {
            attachmentGallery.close(state.chat.id)
            localSearch = LocalMessageSearch.Closed
            auxiliaryLookup = null
            clearActions()
            selectedIds = emptySet()
            pendingForward = null
        }
    }

    val listState = rememberLazyListState()
    // The newest message anchors the bottom even while the IME or action panel resizes the viewport.
    val timeline = remember(canonicalPresentation, archivedForChat) {
        val archiveRows = archivedForChat.values.map { archive -> deletedTombstone(archive.messageId, archive.time) }
        mergeDeletedArchiveTimeline(
            canonicalPresentation.asReversed(), archiveRows, ConversationMessage::id, ConversationMessage::time
        )
    }
    val latestTimeline by rememberUpdatedState(timeline)
    val latestCanonicalMessages by rememberUpdatedState(state.messages)
    val latestCanonicalPresentation by rememberUpdatedState(canonicalPresentation)
    val oldestCanonicalIndex by rememberUpdatedState(remember(state.messages, timeline) {
        val oldestId = state.messages.firstOrNull()?.id
        timeline.indexOfLast { it.id == oldestId }
    })
    val calendar = rememberConversationCalendar(screenActive && timeline.isNotEmpty())
    val group = state.chat.kind == mica.network.ChatKind.GROUP
    val scope = rememberCoroutineScope()
    var pendingJump by remember(state.chat.id) { mutableStateOf<TimelineMessageJump?>(null) }
    var highlightedJump by remember(state.chat.id) { mutableStateOf<TimelineMessageJump?>(null) }

    fun jumpToMessage(id: String) {
        if (!screenActive || id in archivedForChat) return
        highlightedJump = null
        if (latestTimeline.any { it.id == id && !it.removed }) {
            pendingJump = TimelineMessageJump(state.chat.id, id)
        } else {
            pendingJump = null
            if (id.toBigIntegerOrNull() != null) openAuxiliaryLookup(id)
        }
    }

    LaunchedEffect(pendingJump, screenActive, state.status) {
        val request = pendingJump ?: return@LaunchedEffect
        try {
            if (!screenActive || state.status != ConversationStatus.Ready) return@LaunchedEffect
            fun targetIndex() = latestTimeline.indexOfFirst { it.id == request.messageId && !it.removed }
            fun targetIsVisible(index: Int): Boolean {
                val layout = listState.layoutInfo
                val row = layout.visibleItemsInfo.firstOrNull { it.key == request.messageId } ?: return false
                return request.isVisible(index, row.key, row.index, row.offset, row.size,
                    layout.viewportStartOffset, layout.viewportEndOffset)
            }
            val reached = withTimeoutOrNull(1800L) {
                repeat(2) { attempt ->
                    val index = targetIndex()
                    if (index < 0) return@withTimeoutOrNull false
                    if (targetIsVisible(index)) return@withTimeoutOrNull true
                    // A merge can shift the target while the first scroll is in flight.
                    if (attempt > 0 || kotlin.math.abs(listState.firstVisibleItemIndex - index) > 8)
                        listState.scrollToItem(index)
                    else listState.animateScrollToItem(index)
                }
                targetIsVisible(targetIndex())
            } == true
            if (reached && request.isCurrent(pendingJump, state.chat.id)) {
                highlightedJump = request
                delay(1500L)
            }
        } finally {
            if (request.isCurrent(pendingJump, state.chat.id)) {
                highlightedJump = null
                pendingJump = null
            }
        }
    }

    val canPublish = canReact && state.status == ConversationStatus.Ready && !state.sending &&
        state.editing == null && !state.loadingOlder && !state.sendUnconfirmed && !preparingAttachments
    fun discardPollDraft() {
        if (!onDiscardPollDraft()) return
        keyboard?.hide()
        pollEditor = false
        onClearPollSubmission()
    }

    LaunchedEffect(pollSubmission, screenActive) {
        if (screenActive && pollSubmission.closesEditor) {
            keyboard?.hide()
            pollEditor = false
            onClearPollSubmission()
        }
    }
    // Keep the draft open during a reconnect or history load; only publishing is gated.
    if (pollEditor && screenActive && pollDraftAvailable) {
        key(state.chat.id) {
            PollEditor(
                draft = pollDraft,
                currentDraft = currentPollDraft,
                onDraftChange = onUpdatePollDraft,
                canPublish = canPublish, submission = pollSubmission, send = onPoll,
                reviewHistory = { keyboard?.hide(); pollEditor = false },
                close = { discardPollDraft() }
            )
        }
    }
    if (screenActive) {
        val localQuery = localSearch.query
        if (localQuery != null) {
            key(state.chat.id, "local-message-search") {
                MessageLookup(
                    lookupState, catalog, delayed = false, pinnedId = null, jump = { jumpToMessage(it) },
                    close = { localSearch = LocalMessageSearch.Closed }, localQuery = localQuery,
                    onLocalQueryChange = { localSearch = localSearch.withQuery(it) }, hiddenMessageIds = archivedForChat.keys
                )
            }
        } else auxiliaryLookup?.takeUnless { it in archivedForChat }?.let { pane ->
            key(state.chat.id, pane) {
                MessageLookup(lookupState, catalog, pane == "delayed", pane.takeUnless { it == "delayed" },
                    { jumpToMessage(it) }, { auxiliaryLookup = null }, hiddenMessageIds = archivedForChat.keys)
            }
        }
    }
    fun copyMessages(messages: List<ConversationMessage>) {
        copyFullMessageText(context, messages.filter { !it.removed && it.id !in archivedForChat })
    }

    fun currentSelection(ids: Set<String>) = resolveConversationSelection(
        ids, latestCanonicalPresentation, false, ConversationMessage::id, ConversationMessage::removed
    )

    fun toggleSelected(id: String) {
        if (!screenActive || !timelineReady) return
        if (id in selectedIds) selectedIds = selectedIds - id
        else if (currentSelection(setOf(id)).visible.isNotEmpty()) selectedIds = selectedIds + id
    }

    forwardPane?.let { prompt ->
        key(prompt) {
            var submission by remember { mutableStateOf<ForwardSubmission?>(null) }
            val active = submission
            val phase = active?.phase?.collectAsState()?.value
            DisposableEffect(active) { onDispose { active?.attempt?.cancelIfQueued() } }
            fun closeCurrentForward() {
                if (pendingForward !== prompt) return
                val attempt = submission?.attempt
                attempt?.cancelIfQueued()
                if (attempt?.phase == ForwardDispatchPhase.Attempted) selectedIds = emptySet()
                dismissForward(prompt)
            }
            if (phase == ForwardDispatchPhase.Attempted) SideEffect {
                if (submission === active) closeCurrentForward()
            }
            val connected = connection == Connection.Ready
            val sourceAvailable = timelineReady && forwardSelection.completeActionTargets(prompt.messageIds)
                ?.all { messageActionRights(state.chat, it).forward } == true
            val pending = phase?.blocksConfirmation == true
            val notice = when {
                phase == ForwardDispatchPhase.Queued -> "Ожидаем начала пересылки…"
                !sourceAvailable -> "Выбранные сообщения недоступны. Выберите их заново."
                phase == ForwardDispatchPhase.NotAttempted -> "Пересылка не началась. Проверьте подключение и выбор чата."
                !connected -> "Дождитесь подключения, чтобы переслать сообщения."
                else -> null
            }
            ForwardDestinationScreen(destinationChats, notice = notice, pending = pending,
                canConfirm = sourceAvailable && !pending && prompt.source.canConfirm(forwardScope, connected),
                onDismiss = { closeCurrentForward() }) { destinationId ->
                val current = currentSelection(prompt.messageIds).completeActionTargets(prompt.messageIds)
                if (pendingForward === prompt && current != null &&
                    submission?.attempt?.phase?.blocksConfirmation != true &&
                    prompt.source.canConfirm(latestForwardScope, connected) &&
                    current.all { messageActionRights(state.chat, it).forward }) {
                    onForwardMessages(prompt.source, prompt.messageIds, destinationId, false)?.let { submission = it }
                }
            }
        }
    }
    val returnToLatestOffset = with(LocalDensity.current) { 64.dp.roundToPx() }
    val showScrollDown by remember(listState, returnToLatestOffset) {
        derivedStateOf {
            shouldShowTimelineEndControl(
                canScrollToLatest = listState.canScrollBackward,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                firstVisibleOffsetPx = listState.firstVisibleItemScrollOffset,
                revealOffsetPx = returnToLatestOffset
            )
        }
    }
    val profiles by catalog.people.entries.collectAsState()
    // Resolve only the authors in and around the viewport. Never fetch the whole group.
    LaunchedEffect(state.chat.id, group, screenActive, connection, listState) {
        if (!group || !screenActive || connection != Connection.Ready) return@LaunchedEffect
        // A pixel of scroll changes layoutInfo. Rebuild the author set only at row boundaries.
        val bounds by derivedStateOf(structuralEqualityPolicy()) {
            val visible = listState.layoutInfo.visibleItemsInfo
            (visible.firstOrNull()?.index ?: 0) to ((visible.lastOrNull()?.index ?: 10) + 10)
        }
        snapshotFlow {
            val messages = latestTimeline
            val start = bounds.first.coerceIn(0, messages.size)
            val end = bounds.second.coerceIn(start, messages.size)
            buildSet {
                for (index in start until end) {
                    val item = messages[index]
                    if (item.removed) continue
                    if (!item.outgoing) item.senderId?.let(::add)
                    if (item.link?.sourceName.isNullOrBlank()) item.link?.senderId?.toString()?.let(::add)
                }
            }
        }.collect { ids -> catalog.people.resolve(ids) }
    }
    val latestViewed by rememberUpdatedState(onMessageViewed)
    val covered = localSearch.query != null || auxiliaryLookup != null ||
        (pollEditor && pollDraftAvailable) || forwardPane != null || sheetOpen
    val ready = state.status == ConversationStatus.Ready
    val allowReceipts = screenActive && !state.refreshing && !ghostMode && !covered && ready && !state.chat.isSelf
    LaunchedEffect(state.chat.id, allowReceipts) {
        if (!allowReceipts) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val visible = latestTimeline
            // Reverse layout lists the newest visible item first. Skip a stale layout during a merge.
            layout.visibleItemsInfo.firstNotNullOfOrNull { item ->
                val message = visible.getOrNull(item.index) ?: return@firstNotNullOfOrNull null
                if (message.id != item.key || message.outgoing || message.removed ||
                    message.senderId == null || message.time == null) return@firstNotNullOfOrNull null
                val shown = minOf(item.offset + item.size, layout.viewportEndOffset) -
                    maxOf(item.offset, layout.viewportStartOffset)
                val required = minOf(item.size, layout.viewportEndOffset - layout.viewportStartOffset)
                message.id.takeIf { required > 0 && shown * 2 >= required }
            }
        }.collect { id -> if (id != null) latestViewed(state.chat.id, id) }
    }

    var lastVersion by remember(state.chat.id) { mutableLongStateOf(state.scrollToBottomVersion) }
    var newestId by remember(state.chat.id) { mutableStateOf(timeline.firstOrNull()?.id) }
    LaunchedEffect(state.chat.id, timeline.firstOrNull()?.id, state.scrollToBottomVersion) {
        val newest = timeline.firstOrNull()?.id ?: return@LaunchedEffect
        val index = listState.firstVisibleItemIndex
        val scrolling = listState.isScrollInProgress
        val firstVisibleId = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key as? String
        val action = timelineFollowAction(
            previousNewestId = newestId,
            newestId = newest,
            explicitRequest = lastVersion != state.scrollToBottomVersion,
            firstVisibleId = firstVisibleId,
            firstVisibleIndex = index,
            firstVisibleOffsetPx = listState.firstVisibleItemScrollOffset,
            scrolling = scrolling,
            nearEndOffsetPx = returnToLatestOffset
        )
        newestId = newest
        lastVersion = state.scrollToBottomVersion
        when (action) {
            TimelineFollowAction.Stay -> Unit
            // Pin the next layout even if canScrollBackward still reflects the pre-arrival list.
            TimelineFollowAction.FollowArrival -> listState.requestScrollToItem(0)
            TimelineFollowAction.MoveToLatest -> when {
                scrolling -> listState.requestScrollToItem(0)
                index > 8 -> listState.scrollToItem(0)
                listState.canScrollBackward -> listState.animateScrollToItem(0)
                else -> listState.requestScrollToItem(0)
            }
        }
    }
    val latestLoadOlder by rememberUpdatedState(onLoadOlder)
    val canLoad by rememberUpdatedState(
        screenActive && ready && !state.refreshing && state.hasMore && !state.loadingOlder && !state.olderError
    )
    var requestedOlderBoundary by remember(state.chat.id) { mutableStateOf<String?>(null) }
    var awaitingOlderLoad by remember(state.chat.id) { mutableStateOf(false) }
    fun requestOlderHistory(boundary: String, explicit: Boolean = false) {
        val next = nextOlderHistoryBoundary(
            canLoad, latestCanonicalMessages.firstOrNull()?.id, requestedOlderBoundary, awaitingOlderLoad, explicit
        )
        if (boundary != next) return
        requestedOlderBoundary = boundary
        awaitingOlderLoad = true
        latestLoadOlder()
    }

    LaunchedEffect(state.chat.id, awaitingOlderLoad, canLoad) {
        if (awaitingOlderLoad) {
            // The callback can decline while a previous job is still finishing. Don't strand an idle button.
            if (canLoad) delay(250L)
            awaitingOlderLoad = false
        }
    }

    val showOlderHistory by remember(listState, state.chat.id) {
        derivedStateOf {
            val timelineNow = latestTimeline
            val boundary = nextOlderHistoryBoundary(
                canLoad, latestCanonicalMessages.firstOrNull()?.id, requestedOlderBoundary, awaitingOlderLoad, explicit = true
            )
            // The oldest displayed row can be archived; don't use its ID as the history cursor.
            val measuredAtEnd = listState.layoutInfo.visibleItemsInfo.any {
                it.index == timelineNow.lastIndex && it.key == timelineNow.lastOrNull()?.id
            }
            shouldShowOlderHistoryAction(
                boundary, boundary.takeIf { measuredAtEnd }, listState.canScrollForward, listState.isScrollInProgress
            )
        }
    }
    LaunchedEffect(state.chat.id) {
        snapshotFlow {
            val layout = listState.layoutInfo
            val oldest = layout.visibleItemsInfo.lastOrNull()
            val oldestVisible = oldest?.index ?: -1
            if (listState.isScrollInProgress && listState.lastScrolledForward && oldestVisible >= 0 &&
                oldestCanonicalIndex >= 0 && oldestVisible >= oldestCanonicalIndex - 20 &&
                latestTimeline.getOrNull(oldestVisible)?.id == oldest?.key) {
                nextOlderHistoryBoundary(
                    canLoad, latestCanonicalMessages.firstOrNull()?.id, requestedOlderBoundary, awaitingOlderLoad
                )
            } else null
        }.collect { boundary -> if (boundary != null) requestOlderHistory(boundary) }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Palette.canvas)
                .safeDrawingPadding()
        ) {
            Row(Modifier.fillMaxWidth().background(Palette.panel).heightIn(min = Metrics.topBar)
                .padding(horizontal = Metrics.small), verticalAlignment = Alignment.CenterVertically) {
                if (selected.isNotEmpty()) {
                    IconControl(Symbol.Close, "Закрыть") { selectedIds = emptySet(); clearActions() }
                    BasicText(selected.size.toString(), Modifier.weight(1f), style = Type.title)
                    if (selectedRights.any { it.copy }) IconControl(Symbol.Copy, "Копировать") {
                        copyMessages(currentSelection(selection.visibleIds).visible)
                        selectedIds = emptySet()
                    }
                    if (selectedRights.all { it.forward }) IconControl(Symbol.Forward, "Переслать") {
                        openForward(selection.visibleIds)
                    }
                    if (selectedRights.all { it.delete }) IconControl(Symbol.Delete, "Удалить", color = Palette.danger) {
                        openDelete(selected.map(ConversationMessage::id))
                    }
                } else {
                    IconControl(Symbol.Back, "Назад") { back() }
                    ChatBadge(state.chat, 34.dp)
                    Spacer(Modifier.width(Metrics.inset))
                    Column(Modifier.weight(1f)) {
                        BasicText(state.chat.title, style = Type.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (connection != Connection.Ready) ConnectionLabel(connection)
                    }
                    IconControl(if (tools) Symbol.Close else Symbol.More, "Меню переписки") {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        val expand = !tools
                        clearActions()
                        tools = expand
                    }
                }
            }
            DividerLine()
            androidx.compose.animation.AnimatedVisibility(visible = tools,
                enter = androidx.compose.animation.fadeIn(tween(Motion.quick)),
                exit = androidx.compose.animation.fadeOut(tween(Motion.press))) {
                Column(Modifier.fillMaxWidth().background(Palette.panel).padding(horizontal = Metrics.gap)) {
                    MenuRow("Поиск сообщений", {
                        tools = false
                        auxiliaryLookup = null
                        localSearch = LocalMessageSearch.open()
                    }, icon = Symbol.Search)
                    MenuRow("Отложенные сообщения", { tools = false; openAuxiliaryLookup("delayed") }, icon = Symbol.Clock)
                    if (state.chat.canWriteMessages()) MenuRow(if (pollDraft.hasEdits) "Черновик опроса" else "Создать опрос", {
                        tools = false; pollEditor = true
                    }, enabled = pollDraftAvailable && (canPublish || pollDraft.hasEdits) &&
                        !pollSubmission.closesEditor, icon = Symbol.Poll)
                    DividerLine()
                }
            }
            state.chat.pinnedMessage?.takeUnless { it.id in archivedForChat }?.let { pin ->
                Row(Modifier.fillMaxWidth().background(Palette.panel).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    BasicText("Закреплено · ${pin.text}", Modifier.weight(1f).clickable(enabled = screenActive) {
                        if (state.messages.any { it.id == pin.id }) jumpToMessage(pin.id) else {
                            highlightedJump = null
                            pendingJump = null
                            openAuxiliaryLookup(pin.id)
                        }
                    }.padding(vertical = 10.dp), style = uiStyle(color = Palette.ink, fontSize = 14.sp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (canReact) IconControl(Symbol.Close, "Открепить сообщение") {
                        clearActions()
                        openPin(MessagePinIntent(state.chat.id, pin.id, MessagePinOperation.Unpin))
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()
                .pointerInput(hasActions, tools) {
                    if (hasActions || tools) {
                        detectTapGestures { clearActions() }
                    }
                }) {
                when (state.status) {
                    ConversationStatus.Loading -> {
                        var show by remember(state.chat.id) { mutableStateOf(false) }
                        LaunchedEffect(state.chat.id) { kotlinx.coroutines.delay(180); show = true }
                        if (show) BasicText(
                            "Загрузка сообщений...",
                            modifier = Modifier.align(Alignment.Center),
                            style = uiStyle(
                                color = Palette.muted,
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
                                style = uiStyle(
                                    color = Palette.muted,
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
                                style = uiStyle(
                                    color = Palette.ink,
                                    fontSize = 16.sp
                                )
                            )
                        }
                    }

                    ConversationStatus.Ready -> {
                        if (timeline.isEmpty()) {
                            BasicText(
                                "Нет сообщений",
                                modifier = Modifier.align(Alignment.Center),
                                style = uiStyle(
                                    color = Palette.muted,
                                    fontSize = 15.sp
                                )
                            )
                        } else {
                            LazyColumn(
                                state = listState, reverseLayout = true,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = Metrics.inset),
                                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.Bottom)
                            ) {
                                itemsIndexed(timeline, key = { _, item -> item.id }, contentType = { _, item ->
                                    when {
                                        item.hasAttachments -> "media"
                                        item.link != null -> "quote"
                                        else -> "text"
                                    }
                                }) { index, message ->
                                    val previous = timeline.getOrNull(index + 1)
                                    val next = timeline.getOrNull(index - 1)
                                    val zone = calendar.zone
                                    val day = remember(message.time, zone) { messageDay(message.time, zone) }
                                    val firstOfDay = day != null &&
                                        day != remember(previous?.time, zone) { messageDay(previous?.time, zone) }
                                    val above = remember(previous, message, group, zone) { sameMessageRun(previous, message, group, zone) }
                                    val below = remember(next, message, group, zone) { sameMessageRun(message, next, group, zone) }
                                    val reactionPending = screenActive && message.id in pendingReactionIds
                                    Column(Modifier.fillMaxWidth()) {
                                        if (firstOfDay) ConversationDateSeparator(day, calendar)
                                        else if (!above && previous != null) Spacer(Modifier.height(6.dp))
                                        ConversationBubble(
                                            message = message, chat = state.chat, catalog = catalog, player = player,
                                            deletedArchive = archivedForChat[message.id].takeIf {
                                                message.removed && !message.outgoing
                                            },
                                            zone = zone,
                                            joinedAbove = above, joinedBelow = below,
                                            author = if (group && !message.outgoing)
                                                profiles[message.senderId] else null,
                                            bottomOfRun = !below || (group && !message.outgoing &&
                                                remember(listState, index) {
                                                    derivedStateOf { listState.firstVisibleItemIndex == index }
                                                }.value),
                                            sourceName = message.link?.senderId?.toString()?.let { id ->
                                                state.chat.members[id]?.takeIf(String::isNotBlank) ?: profiles[id]?.name
                                            },
                                            reactionPending = reactionPending,
                                            onReact = if (canReact && selected.isEmpty() && !message.removed)
                                                { emoji -> onReact(message.id, emoji) } else null,
                                            onDetails = { clearActions(); details = message },
                                            selected = !message.removed &&
                                                (message.id in selection.visibleIds || menuMessage?.id == message.id),
                                            jumpHighlighted = screenActive && highlightedJump?.marksRow(
                                                state.chat.id, message.id, message.removed
                                            ) == true,
                                            selectionMode = selected.isNotEmpty(),
                                            attachmentActionsEnabled = screenActive && selected.isEmpty(),
                                            onOpenPhoto = openPhoto,
                                            cancelPhotoSave = photoSave.pending?.takeIf {
                                                it.viewer == null && it.messageId == message.id
                                            }?.let { { photoSave.cancel() } },
                                            onSelect = { toggleSelected(message.id) },
                                            onMenu = if (screenActive && !message.removed) {{ anchor ->
                                                val show = menuId != message.id
                                                // Opening the menu can finish the IME session and dispose the field.
                                                val beforeMenu = if (show && message.extras.sticker?.setId != null) input.value else null
                                                focusManager.clearFocus()
                                                keyboard?.hide()
                                                clearActions()
                                                if (show) {
                                                    menuField = beforeMenu
                                                    menuAnchor = anchor
                                                }
                                            }} else null,
                                            onSwipeReply = if (screenActive && selected.isEmpty() &&
                                                !message.removed && state.chat.canWriteMessages()) {{
                                                    clearActions()
                                                    onReply(message)
                                                }} else null,
                                            onQuote = message.link?.takeIf {
                                                it.kind == mica.network.MessageLinkKind.Reply &&
                                                    (it.chatId == null || it.chatId.toString() == state.chat.id)
                                            }?.messageId?.toString()?.let { id -> { jumpToMessage(id) } },
                                            fileTransfers = transfers[message.id].orEmpty(),
                                            onFileAction = if (screenActive && selected.isEmpty() && !message.removed) { attachment ->
                                                onFileDownload(message.id, attachment)
                                            } else null,
                                            onSaveArchivedAttachment = if (screenActive && selected.isEmpty() &&
                                                message.removed && !message.outgoing) { attachment ->
                                                onArchivedAttachment(message.id, attachment)
                                            } else null
                                        )
                                    }
                                }
                            }

                            if (state.loadingOlder || state.olderError || showOlderHistory) {
                                Box(
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    when {
                                        state.loadingOlder -> Box(
                                            Modifier.background(Palette.control, Metrics.shape)
                                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                        ) { HistoryLoadingIndicator() }
                                        state.olderError -> OlderHistoryButton(
                                            "Повторить загрузку", enabled = screenActive, click = onLoadOlder
                                        )
                                        else -> OlderHistoryButton("Загрузить более ранние сообщения") {
                                            if (showOlderHistory) latestCanonicalMessages.firstOrNull()?.id?.let {
                                                requestOlderHistory(it, explicit = true)
                                            }
                                        }
                                    }
                                }
                            }

                            if (showScrollDown) {
                                Control("К последнему сообщению", {
                                    scope.launch {
                                        if (listState.firstVisibleItemIndex > 8) listState.scrollToItem(0)
                                        else listState.animateScrollToItem(0)
                                    }
                                }, Modifier.align(Alignment.BottomEnd).padding(Metrics.inset), framed = true, shape = Metrics.pill) {
                                    LineIcon(Symbol.Down)
                                }
                            }
                        }
                    }
                }
            }

            details?.takeUnless { it.id in archivedForChat }?.let { ReactionDetails(catalog, state.chat, it) { details = null } }
            visiblePin?.let { intent ->
                val unpin = intent.operation == MessagePinOperation.Unpin
                ActionPanel(if (unpin) "Открепить сообщение?" else "Закрепить сообщение?", { closePin(intent) }) {
                    BasicText("Изменение видно участникам чата.", style = uiStyle(color = Palette.muted))
                    if (unpin) MessageActionText("Открепить", { confirmPin(intent, false) }, enabled = canReact)
                    else {
                        MessageActionText("Закрепить без уведомления", { confirmPin(intent, false) }, enabled = canReact)
                        MessageActionText("Закрепить и уведомить", { confirmPin(intent, true) }, enabled = canReact)
                    }
                }
            }
            directStickerPicker?.let { opened ->
                key(opened) {
                    StickerPicker(catalog, state.chat, emptyList(), opened.packId, canPublish,
                        insert = { emoji ->
                            val field = opened.fieldAtMenuOpen
                            if (directStickerPicker !== opened || field == null) ComposerEmojiInsertion.DraftUnavailable
                            else insertEmojiForCurrentDraft(draftKey, field, emoji).also {
                                if (it is ComposerEmojiInsertion.Applied) directStickerPicker = null
                            }
                        }, send = { directStickerPicker = null; onSendSticker(it) }, dismiss = { directStickerPicker = null })
                }
            }

            if (activeAnchor != null) menuMessage?.let { message ->
                val rights = messageActionRights(state.chat, message)
                val fieldAtMenuOpen = menuField
                val favorite = remember(destinationChats, state.chat.isSelf) {
                    if (state.chat.isSelf) null else destinationChats.singleOrNull { it.isSelf && it.canWriteMessages() }
                }
                val messageIsPinned = pinId == message.id
                val exportPhoto = (activeAnchor.pressedPhoto ?: message.attachments.filterIsInstance<ChatAttachment.Photo>()
                    .singleOrNull())?.takeIf { photoSave.pending == null && photoHistory.canExport(message.id, it) }
                MessageContextMenu(
                    activeAnchor, rights, reactions = message.extras.reactions,
                    reactionPending = screenActive && message.id in pendingReactionIds,
                    onReact = if (canReact) { emoji -> onReact(message.id, emoji) } else null,
                    onDetails = { details = message },
                    pinned = messageIsPinned,
                    onPin = if (canReact) {{
                        val operation = if (messageIsPinned) MessagePinOperation.Unpin else MessagePinOperation.Pin
                        openPin(MessagePinIntent(state.chat.id, message.id, operation))
                    }} else null,
                    onPack = message.extras.sticker?.setId?.let { id ->
                        { directStickerPicker = DirectStickerPicker(id, fieldAtMenuOpen) }
                    },
                    onDismiss = {
                        if (menuAnchor === activeAnchor) { menuAnchor = null; menuField = null }
                    }, onReply = { onReply(message) },
                    onCopy = { copyMessages(listOf(message)) }, onForward = { openForward(setOf(message.id)) },
                    onEdit = { onEdit(message) }, onDelete = { openDelete(listOf(message.id)) },
                    onSelect = { toggleSelected(message.id) },
                    onSave = favorite?.takeIf { rights.forward && connection == Connection.Ready }?.let { saved ->
                        { forwardScope?.let { onForwardMessages(it, setOf(message.id), saved.id, true) } }
                    },
                    onExportPhoto = exportPhoto?.let { item -> { photoSave.start(message.id, item) } },
                    onShare = message.text?.takeIf { rights.copy }?.let { body ->
                        { shareMessageText(context, body) }
                    },
                    onSelectText = if (rights.copy) {{ textSelection = message.id }} else null
                )
            }
            textSelection?.let { id ->
                val message = canonicalPresentation.firstOrNull { it.id == id && !it.removed }
                val content = message?.text
                if (content == null) LaunchedEffect(id) { textSelection = null }
                else ActionPanel("Выделить текст", { textSelection = null }) {
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        BasicText(content, Modifier.padding(Metrics.gap), style = Type.body)
                    }
                    MessageActionText("Копировать целиком", { copyMessages(listOf(message)); textSelection = null })
                }
            }

            if (requestedDelete != null && deleting.isNotEmpty()) key(requestedDelete) {
                DeleteMessagesPanel(deleting.size, deleting.all { messageActionRights(state.chat, it).deleteForEveryone },
                    onDismiss = { dismissDelete(requestedDelete) }) { forEveryone ->
                    if (pendingDelete === requestedDelete) {
                        dismissDelete(requestedDelete)
                        val intent = requestedDelete.confirm(latestDeleteScope, forEveryone)
                        if (intent != null && currentSelection(requestedDeleteIds).completeActionTargets(requestedDeleteIds) != null) {
                            latestDeleteAction(intent)
                            selectedIds = emptySet()
                        }
                    }
                }
            }

            val errorScope = ErrorDraftAttachmentScope(state.chat.id, deliveryAccountId, deliveryConversationInstance)
            val showErrorAttachments = state.status == ConversationStatus.Error && !hasActions && selected.isEmpty()
            val removalLocked = state.editing != null || state.sending || preparingAttachments
            val errorAttachments = remember(errorScope, showErrorAttachments, screenActive, removalLocked, outgoingAttachments) {
                ErrorDraftAttachmentControls.forHistoryError(errorScope, showErrorAttachments, screenActive, removalLocked,
                    outgoingAttachments.map(OutgoingAttachment::id))
            }
            val latestErrorAttachments by rememberUpdatedState(errorAttachments)
            val latestRemoveErrorAttachment by rememberUpdatedState(onRemoveAttachment)
            if (errorAttachments != null) {
                val remove: (String) -> Unit = { id ->
                    latestErrorAttachments?.removalId(errorAttachments.scope, id)?.let(latestRemoveErrorAttachment)
                }
                DividerLine()
                BasicText("Вложения в черновике", Modifier.fillMaxWidth().background(Palette.panel)
                    .padding(horizontal = Metrics.inset, vertical = Metrics.gap), style = Type.secondary)
                if (voiceItem != null) {
                    Row(Modifier.fillMaxWidth().background(Palette.panel).padding(horizontal = Metrics.inset),
                        verticalAlignment = Alignment.CenterVertically) {
                        BasicText("Голосовая запись", Modifier.weight(1f), style = Type.label)
                        IconControl(Symbol.Close, "Удалить запись", enabled = errorAttachments.removalEnabled) {
                            remove(voiceItem.id)
                        }
                    }
                } else {
                    OutgoingAttachmentPanel(outgoingAttachments, removalEnabled = errorAttachments.removalEnabled, onRemove = remove)
                }
            }

            if (!hasActions && selected.isEmpty() && !archivedMode && timelineReady && textComposerKind) {
                state.sendError?.let { error ->
                    BasicText(
                        error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = 16.dp,
                                vertical = 5.dp
                            ),
                        style = uiStyle(
                            color = Palette.danger,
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
                        style = uiStyle(
                            color = Palette.ink,
                            fontSize = 13.sp
                        )
                    )
                }

                val draftBytes = remember(state.draft) { state.draft.toByteArray(Charsets.UTF_8).size }

                if (draftBytes > 4096) {
                    BasicText(
                        "Превышен допустимый размер сообщения",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = 16.dp,
                                vertical = 5.dp
                            ),
                        style = uiStyle(
                            color = Palette.danger,
                            fontSize = 12.sp
                        )
                    )
                }

                if (outgoingAttachments.isNotEmpty() && voiceItem == null) {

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
                                style = uiStyle(color = Palette.muted, fontSize = 13.sp)
                            )
                            Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp)
                                .background(Palette.control)) {
                                Box(Modifier.fillMaxWidth(uploadProgress.fraction.coerceIn(0f, 1f))
                                    .fillMaxHeight().background(Palette.ink))
                            }
                        }
                        BasicText(
                            "Отменить",
                            modifier = Modifier.clickable(enabled = screenActive, role = Role.Button,
                                onClick = onCancelUpload).padding(8.dp),
                            style = uiStyle(color = Palette.ink, fontSize = 14.sp)
                        )
                    }
                }

                DividerLine()
                state.editing?.let {
                    MessageComposerMode(MessageComposerKind.Edit, "Редактирование", it.quoteText(), onCancelMode)
                }
                state.reply?.let {
                    val link = it.replyLink(state.chat)
                    val source = link.sourceName ?: profiles[it.senderId]?.name
                    MessageComposerMode(
                        MessageComposerKind.Reply,
                        source?.let { name -> "Ответ • $name" } ?: "Ответ",
                        it.quoteText(), onCancelMode, { jumpToMessage(it.id) }
                    )
                }

                if (voiceItem != null && state.editing == null) {
                    VoicePreview(checkNotNull(voiceItem.recording), { onRemoveAttachment(voiceItem.id) }, onSend,
                        canSend = connection == Connection.Ready && screenActive && !state.loadingOlder &&
                            !state.sendUnconfirmed && state.status == ConversationStatus.Ready,
                        busy = state.sending || !screenActive)
                } else MessageComposer(
                    text = state.draft,
                    microphone = outgoingAttachments.isEmpty() && state.chat.canWriteMessages() && !sheetOpen,
                    onVoiceReady = onVoiceReady, stopPlayback = player::stop,
                    chat = state.chat,
                    members = remember(state.chat.members, canonicalPresentation, profiles, group) {
                        if (!group) emptyMap() else buildMap {
                            for (item in canonicalPresentation.asReversed()) {
                                val id = item.senderId ?: continue
                                if (!item.outgoing && !item.removed) put(id, profiles[id]?.name.orEmpty())
                                if (size >= 512) break
                            }
                            state.chat.members.forEach { (id, name) ->
                                put(id, name.ifBlank { profiles[id]?.name.orEmpty() })
                            }
                        }
                    },
                    onOptions = onOptions,
                    draftKey = draftKey, input = input,
                    deliveryScope = DeliveryDialogScope(deliveryDialogProcessId, deliveryAccountId, state.chat.id,
                        deliveryConversationInstance, state.reply?.id),
                    deliveryActive = screenActive && state.editing == null,
                    marks = state.marks,
                    onMarks = onMarks,
                    catalog = catalog,
                    recent = remember(canonicalPresentation) {
                        canonicalPresentation.asReversed().asSequence().mapNotNull { it.extras.sticker }
                            .distinctBy { it.id }.take(40).toList()
                    },
                    onSendSticker = onSendSticker,
                    stickersAllowed = connection == Connection.Ready && !state.loadingOlder && state.chat.canWriteMessages(),
                    onTextChange = onDraftChange,
                    onInsertEmoji = { emoji -> insertEmojiForCurrentDraft(draftKey, null, emoji) },
                    onSend = onSend,
                    onOpenAttachments = {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        if (screenActive) attachmentGallery.open(state.chat.id)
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
        key(state.chat.id) {
            AttachmentSheet(
                opened = galleryOpening,
                access = galleryAccess,
                accessRevision = galleryAccessRevision,
                existing = outgoingAttachments,
                onDismiss = { attachmentGallery.close(state.chat.id) },
                onPermission = onGalleryPermission,
                onSystemPicker = { type ->
                    attachmentGallery.close(state.chat.id)
                    onSelectAttachment(type)
                },
                onPhotos = {
                    attachmentGallery.close(state.chat.id)
                    onSelectPhotos(it)
                }
            )
        }
    }
}

private fun deletedTombstone(id: String, time: Long?) = ConversationMessage(
    id = id, senderId = null, time = time, text = null, outgoing = false, removed = true, hasAttachments = false
)

@Composable
private fun ConversationBubble(
    player: ConversationPlayer,
    message: ConversationMessage,
    deletedArchive: ArchivedDeletedMessage?,
    chat: Chat,
    zone: ZoneId,
    catalog: MessageCatalog,
    reactionPending: Boolean,
    onReact: ((String) -> Unit)?,
    onDetails: () -> Unit,
    selected: Boolean,
    jumpHighlighted: Boolean,
    joinedAbove: Boolean,
    joinedBelow: Boolean,
    author: Participant?,
    bottomOfRun: Boolean,
    sourceName: String?,
    selectionMode: Boolean,
    attachmentActionsEnabled: Boolean,
    onOpenPhoto: (PhotoAlbumIdentity, Int) -> Unit,
    cancelPhotoSave: (() -> Unit)?,
    onSelect: () -> Unit,
    onMenu: ((MessageMenuAnchor) -> Unit)?,
    onSwipeReply: (() -> Unit)?,
    onQuote: (() -> Unit)?,
    fileTransfers: Map<String, ChatsViewModel.FileTransfer> = emptyMap(),
    onFileAction: ((ChatAttachment.File) -> Unit)? = null,
    onSaveArchivedAttachment: ((ArchivedDeletedAttachment) -> Unit)? = null
) {
    val outgoing = message.outgoing
    val groupIncoming = chat.kind == mica.network.ChatKind.GROUP && !outgoing && !message.removed
    val sender = if (groupIncoming) chat.members[message.senderId]?.takeIf(String::isNotBlank)
        ?: author?.name ?: "Участник" else null
    val maxBubble = (LocalConfiguration.current.screenWidthDp.dp *
        if (selectionMode && groupIncoming) .65f else if (selectionMode) .71f else .81f).coerceAtMost(490.dp)
    val voice = message.attachments.singleOrNull() as? ChatAttachment.Audio
    val voiceOnly = voice != null && message.text.isNullOrBlank() && !message.removed &&
        message.extras.reactions.counts.isEmpty() && !message.edited
    val bubbleWidth = if (voiceOnly)
        minOf(maxBubble, (208 + (voice.durationMs() / 1000).coerceAtMost(24) * 4).dp) else maxBubble
    val plainSticker = message.extras.sticker != null && message.text.isNullOrBlank() && message.link == null
    val normalTint = if (plainSticker && message.extras.sticker?.url != null) Color.Transparent
        else if (outgoing) Palette.hover else Palette.control
    val tint = if (selectionMode) animateColorAsState(
        if (selected) Palette.hover else normalTint, tween(Motion.normal), label = "Message selection"
    ).value else if (selected) Palette.hover else normalTint
    var drag by remember(message.id) { mutableFloatStateOf(0f) }
    val returning = remember(message.id) { lazy(LazyThreadSafetyMode.NONE) {
        androidx.compose.animation.core.Animatable(0f)
    } }
    val scope = rememberCoroutineScope()
    fun release() {
        val from = drag
        if (from == 0f) return
        scope.launch {
            returning.value.snapTo(from)
            drag = 0f
            returning.value.animateTo(0f, tween(Motion.quick))
        }
    }
    val latestReply by rememberUpdatedState(onSwipeReply)

    val shape = remember(outgoing, joinedAbove, joinedBelow) { bubbleShape(outgoing, joinedAbove, joinedBelow) }
    val selectRow = if (selectionMode && !message.removed) Modifier
        .semantics { this.selected = selected }.clickable(role = Role.Checkbox, onClick = onSelect) else Modifier
    Row(Modifier.fillMaxWidth().then(selectRow), verticalAlignment = Alignment.CenterVertically) {
        if (selectionMode) {
            Box(Modifier.width(32.dp).heightIn(min = Metrics.touch), contentAlignment = Alignment.CenterStart) {
                if (!message.removed) Box(Modifier.size(20.dp).clip(Metrics.pill)
                    .background(if (selected) Palette.ink else Color.Transparent)
                    .border(1.dp, if (selected) Palette.ink else Palette.muted, Metrics.pill),
                    contentAlignment = Alignment.Center) {
                    if (selected) LineIcon(Symbol.Check, 15.dp, Palette.canvas)
                }
            }
        }
        if (sender != null) {
            Box(Modifier.width(42.dp).align(Alignment.Bottom)) {
                if (bottomOfRun) Box(Modifier.size(33.dp).background(Palette.hover, Metrics.pill)
                    .semantics { contentDescription = "Аватар · $sender" }, contentAlignment = Alignment.Center) {
                    ProfilePicture(sender, author?.avatar, small = true)
                }
            }
        }
        if (outgoing) Spacer(Modifier.weight(1f))
        val gesture = if (onSwipeReply == null) Modifier else Modifier.pointerInput(message.id) {
            var distance = 0f
            detectHorizontalDragGestures(onDragStart = { distance = 0f }, onDragEnd = {
                if (distance > 56.dp.toPx()) latestReply?.invoke()
                release()
            }, onDragCancel = { release() }) { change, amount ->
                distance = (distance + amount).coerceIn(0f, 84.dp.toPx())
                drag = distance * .7f
                change.consume()
            }
        }
        val anchor = remember(message.id, outgoing) { MessageMenuAnchor(message.id, outgoing) }
        val openMenu: (() -> Unit)? = onMenu?.let { show ->
            { if (anchor.target(null)) show(anchor) }
        }
        val actions = when {
            selectionMode -> Modifier
            openMenu != null -> Modifier.onGloballyPositioned { anchor.placed(it, selected) }.combinedClickable(
                interactionSource = null, indication = null,
                onClick = openMenu, onLongClickLabel = "Действия с сообщением", onLongClick = openMenu,
                onDoubleClick = onReact?.takeUnless { reactionPending }?.let { react -> { react("👍") } }
            )
            else -> Modifier
        }
        Column(
            Modifier
                .widthIn(min = 62.dp, max = bubbleWidth)
                .drawWithContent {
                    // Translate during a swipe without allocating a graphics layer for every row.
                    val x = if (drag != 0f) drag else if (returning.isInitialized()) returning.value.value else 0f
                    if (x == 0f) drawContent() else translate(left = x) { this@drawWithContent.drawContent() }
                }
                .then(if (!joinedBelow && !plainSticker) Modifier.bubbleTail(outgoing, tint) else Modifier)
                .then(gesture)
                .then(actions)
                .background(tint, shape)
                .then(when {
                    jumpHighlighted -> Modifier.background(Palette.ink.copy(alpha = .10f), shape)
                        .border(1.dp, Palette.ink.copy(alpha = .72f), shape)
                        .semantics { stateDescription = "Сообщение после перехода" }
                    selected -> Modifier.border(Metrics.hairline, Palette.muted, shape)
                    else -> Modifier
                })
                .padding(
                    horizontal = 12.dp,
                    vertical = 7.dp
                )
        ) {
            if (!joinedAbove && sender != null) {
                BasicText(sender, Modifier.padding(bottom = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = Type.sender)
            }
            val messageLink = message.link

            if (!message.removed && messageLink != null) {
                val isReply = messageLink.kind == mica.network.MessageLinkKind.Reply
                val title = if (isReply) messageLink.sourceName ?: sourceName ?: "Ответ на сообщение" else "Пересланное сообщение"
                val detail = if (isReply) messageLink.previewText else messageLink.sourceName ?: sourceName
                Row(Modifier.width(IntrinsicSize.Max).height(IntrinsicSize.Min)
                    .clip(Metrics.compact).background(if (outgoing) Palette.line else Palette.hover)
                    .clickable(enabled = onQuote != null && !selectionMode) { onQuote?.invoke() }) {
                    Spacer(Modifier.width(3.dp).fillMaxHeight().background(Palette.muted))
                    Column(Modifier.padding(horizontal = 9.dp, vertical = 5.dp)) {
                        BasicText(title, style = Type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!detail.isNullOrBlank()) BasicText(detail, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = Type.secondary.copy(color = Palette.ink))
                    }
                }
                Spacer(Modifier.height(Metrics.small))
            }

            val poll = message.extras.poll?.takeUnless { message.removed }
            if (poll != null) PollCard(chat, message.id, poll, catalog, onReact != null)
            val sticker = message.extras.sticker?.takeUnless { message.removed }
            if (sticker != null) StickerImage(sticker, Modifier.size(154.dp))
            val showAttachments =
                !message.removed &&
                    sticker == null && poll == null && message.attachments.isNotEmpty()

            if (showAttachments) {

                Box {
                    ConversationAttachments(
                        player = player, messageId = message.id, interactive = attachmentActionsEnabled,
                        attachments = message.attachments,
                        fileTransfers = fileTransfers,
                        onFileAction = onFileAction,
                        onMenu = openMenu, onOpenPhoto = onOpenPhoto,
                        onPhotoMenu = onMenu?.let { show -> { photo -> if (anchor.target(photo)) show(anchor) } }
                    )
                    if (cancelPhotoSave != null) {
                        CancelPhotoSave(cancelPhotoSave, Modifier.align(Alignment.TopEnd).padding(Metrics.small))
                    }
                    if (voiceOnly) MessageStamp(message, zone, Modifier.align(Alignment.BottomEnd))
                }

                if (!message.text.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                }
            }

            if (message.removed && deletedArchive != null) {
                DeletedArchiveContent(deletedArchive, onSaveArchivedAttachment)
            }

            val content = when {
                message.removed && deletedArchive != null -> null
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
                message.extras.marks.isEmpty() && message.extras.reactions.counts.isEmpty() &&
                !message.hasAttachments && !message.text.contains("http", ignoreCase = true)
            if (inlineTime) {
                StampedText(message.text.orEmpty()) { MessageStamp(message, zone, Modifier) }
            } else if (content != null) {
                if (!message.removed && !message.text.isNullOrBlank()) {
                    RichMessage(content, message.extras.marks, !selectionMode)
                } else {
                    BasicText(content, style = uiStyle(color = if (message.removed) Palette.muted else Palette.ink,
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
                    style = uiStyle(
                        color = Palette.ink,
                        fontSize = 13.sp
                    )
                )
            }

            if (!message.removed && !selectionMode) {
                ReactionBar(message.extras.reactions, reactionPending, onReact, onDetails)
            }
            if (!inlineTime && !voiceOnly) MessageStamp(message, zone, Modifier.align(Alignment.End).padding(top = 2.dp))
        }
    }
}

@Composable
private fun DeletedArchiveContent(
    archive: ArchivedDeletedMessage,
    onSave: ((ArchivedDeletedAttachment) -> Unit)?
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LineIcon(Symbol.Delete, 15.dp, Palette.muted)
            BasicText("Сообщение удалено", style = Type.metadata)
        }
        archive.text?.takeIf(String::isNotBlank)?.let {
            BasicText(it, style = uiStyle(color = Palette.ink, fontSize = 16.sp, lineHeight = 22.sp))
        }
        archive.attachments.forEach { attachment ->
            val saveAction = if (onSave == null) Modifier else Modifier.clickable(
                role = Role.Button, onClickLabel = "Сохранить копию"
            ) { onSave(attachment) }
            Row(
                Modifier.fillMaxWidth().heightIn(min = Metrics.touch).clip(Metrics.compact)
                    .background(Palette.panel).then(saveAction).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LineIcon(Symbol.Attachment, 18.dp, Palette.muted)
                Column(Modifier.weight(1f)) {
                    BasicText(attachment.name, style = Type.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val size = AttachmentFileInfo.formatSize(attachment.size)
                    BasicText(if (onSave == null) size else "$size · Сохранить…", style = Type.metadata)
                }
                if (onSave != null) LineIcon(Symbol.Down, 18.dp, Palette.ink)
            }
        }
    }
}

@Composable
private fun MessageStamp(message: ConversationMessage, zone: ZoneId, modifier: Modifier) {
    val time = remember(message.time, zone) { conversationTime(message.time, zone) }
    if (time.isBlank()) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(if (message.edited && !message.removed) "изменено · $time" else time,
            style = uiStyle(color = Palette.muted, fontSize = 11.sp))
        if (message.outgoing && !message.removed) MessageAcceptedIndicator()
    }
}

@Composable
private fun HistoryLoadingIndicator() = MicaLoadingIndicator(diameter = 22.dp)

@Composable
private fun OlderHistoryButton(label: String, enabled: Boolean = true, click: () -> Unit) {
    Control(label, click, enabled = enabled, framed = true, shape = Metrics.pill) {
        BasicText(label, Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = uiStyle(color = if (enabled) Palette.ink else Palette.disabled, fontSize = 13.sp))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MessageComposer(
    text: String,
    microphone: Boolean,
    onVoiceReady: (VoiceDraft) -> Boolean,
    stopPlayback: () -> Unit,
    chat: Chat,
    members: Map<String, String>,
    onOptions: (mica.network.Delivery) -> Unit,
    draftKey: ConversationComposerScope,
    input: MutableState<TextFieldValue>,
    deliveryScope: DeliveryDialogScope,
    deliveryActive: Boolean,
    marks: List<TextMark>,
    onMarks: (List<TextMark>) -> Unit,
    catalog: MessageCatalog,
    recent: List<Sticker>,
    onSendSticker: (Sticker) -> Unit,
    stickersAllowed: Boolean,
    onTextChange: (String, ComposerEditHint?) -> Unit,
    onInsertEmoji: (String) -> ComposerEmojiInsertion,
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
    val deliveryDraft = rememberDeliveryDialogDraft(deliveryScope, deliveryActive)
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val canRecord = android.os.Build.VERSION.SDK_INT >= 29 && microphone &&
        attachmentEnabled && text.isEmpty() && draftKey.editId == null
    val (capture, start) = rememberVoiceRecorder(chat.id, canRecord, onVoiceReady) {
        stopPlayback()
        picker = false
        focus.clearFocus()
        keyboard?.hide()
    }
    if (capture.recording) {
        VoiceRecording(capture, onVoiceReady)
        return
    }
    if (deliveryActive && deliveryDraft.value.isOpen) {
        DeliveryDialog(deliveryDraft, onOptions)
        return
    }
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
                    val hint = ComposerEditHint.replacing(text, at, cursor)
                    onTextChange(next, hint)
                    onMarks(adjustMarks(text, next, marks, hint) + TextMark("USER_MENTION", at, mention.length, entityId = id.toLongOrNull()))
                }
            }
        }
    }
    val toolbar = remember(draftKey) { ComposerToolbar() }
    if (!sending && !picker) {
        toolbar.Actions()
        FormatBar(value, marks, onMarks)
    }
    val canSend = sendingEnabled
    val sendColor by animateColorAsState(if (canSend) Palette.ink else Palette.disabled,
        tween(Motion.quick), label = "Send color")
    Row(Modifier.fillMaxWidth().background(Palette.panel).padding(horizontal = Metrics.small, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Metrics.small)) {
        AttachmentButton(enabled = attachmentEnabled, onClick = { picker = false; onOpenAttachments() })
        CompositionLocalProvider(androidx.compose.ui.platform.LocalTextToolbar provides toolbar) {
            BasicTextField(
                value = value,
                onValueChange = {
                    if (it.text.length <= 4096) {
                        val previous = field
                        field = it
                        if (it.text != previous.text) {
                            val hint = ComposerEditHint.fromField(
                                previous.text, it.text, previous.selection.start, previous.selection.end,
                                it.selection.start, it.selection.end
                            )
                            onTextChange(it.text, hint)
                        }
                    }
                },
                visualTransformation = remember(marks) {
                    if (marks.isEmpty()) androidx.compose.ui.text.input.VisualTransformation.None
                    else androidx.compose.ui.text.input.VisualTransformation {
                        androidx.compose.ui.text.input.TransformedText(styledMessage(it.text, marks),
                            androidx.compose.ui.text.input.OffsetMapping.Identity)
                    }
                },
                readOnly = sending,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = Metrics.touch, max = 140.dp),
                textStyle = Type.body,
                cursorBrush = SolidColor(Palette.ink),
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
                                horizontal = Metrics.small,
                                vertical = 11.dp
                            ),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (text.isEmpty()) {
                            BasicText(
                                "Сообщение",
                                style = uiStyle(
                                    color = Palette.muted,
                                    fontFamily = Type.inter, fontSize = 16.sp
                                )
                            )
                        }

                        field()
                    }
                }
            )

        }
        if (!sending) {
            if (picker) {
                // The picker header owns Close; keep the draft and Send from shifting.
                Spacer(Modifier.size(Metrics.touch))
            } else IconControl(Symbol.Smile, "Эмодзи и стикеры") {
                // Give the picker room without finishing the editor's current selection.
                keyboard?.hide()
                picker = true
            }
        }
        if (canRecord) VoiceMic(start) else Box(
            modifier = Modifier
                .size(Metrics.touch)
                .clip(Metrics.pill)
                .background(if (canSend) Palette.hover else Color.Transparent)
                .semantics {
                    contentDescription = if (draftKey.editId != null) "Сохранить изменения" else "Отправить сообщение"
                }
                .combinedClickable(
                    enabled = canSend,
                    role = Role.Button,
                    onLongClickLabel = if (deliveryActive) "Параметры отправки" else null,
                    onLongClick = if (deliveryActive) {{
                        picker = false
                        focus.clearFocus()
                        keyboard?.hide()
                        deliveryDraft.value = DeliveryDialogDraft.open()
                    }} else null,
                    onClick = onSend
                ),
            contentAlignment = Alignment.Center
        ) {
            if (sending) HistoryLoadingIndicator()
            else LineIcon(if (draftKey.editId != null) Symbol.Check else Symbol.Send, color = sendColor)
        }
    }
    if (picker) StickerPicker(catalog, chat, recent, null, stickersAllowed && attachmentEnabled,
        insert = { emoji ->
            if (!picker) ComposerEmojiInsertion.DraftUnavailable
            else onInsertEmoji(emoji).also {
                if (it is ComposerEmojiInsertion.Applied) picker = false
            }
        }, send = { picker = false; onSendSticker(it) }, dismiss = { picker = false })
}

@Composable
private fun ConversationDateSeparator(
    day: LocalDate,
    calendar: ConversationCalendar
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
                .padding(
                    horizontal = 14.dp,
                    vertical = 5.dp
                )
        ) {
            BasicText(
                text = remember(day, calendar.today) { calendar.label(day) },
                style = uiStyle(
                    color = Palette.muted,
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
            color = Palette.ink,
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
            color = Palette.ink,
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
