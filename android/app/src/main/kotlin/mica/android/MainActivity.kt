package mica.android

import androidx.compose.ui.graphics.toArgb

import android.os.Bundle
import androidx.activity.result.PickVisualMediaRequest
import android.content.Intent
import android.app.Activity
import android.widget.Toast
import android.webkit.MimeTypeMap
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle

// Background/offline reconnect states still have the same locally available account snapshot.
private val ChatScreen.hasExportSnapshot: Boolean
    get() = hasSnapshot && connection != Connection.AuthorizationRequired

class MainActivity : ComponentActivity() {
    private val model: ChatsViewModel by viewModels()
    private val attachmentGallery: AttachmentGalleryViewModel by viewModels()
    private val attachmentExport: AttachmentExportViewModel by viewModels()
    private val appUpdates: MimpUpdateViewModel by viewModels()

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

        val access = GalleryPermissions.current(this)
        attachmentGallery.clearPhotosWithoutFullAccess(access)
        galleryAccessFlow.value = access
    }

    internal fun requestGalleryAccess() {

        if (
            galleryPermissionPending ||
            exportingFile ||
            pendingAttachmentPicker != null ||
            attachmentGallery.replacement.forChat(model.conversation.value?.chat?.id) != null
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

    private var pendingAttachmentPicker: AttachmentPickerRequest? = null

    private var attachmentReplacementDialog:
        android.app.AlertDialog? = null
    private var displayedReplacement: AttachmentReplacement.Proposal<android.net.Uri>? = null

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

    private val outgoingVideoPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        completeAttachmentSelection(it, OutgoingAttachmentType.Video)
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

        val request = pendingAttachmentPicker ?: return
        if (request.type != type) return
        pendingAttachmentPicker = null
        if (uris.isEmpty()) return
        if (!request.matches(model.attachmentPickerScope(), type)) {
            Toast.makeText(this, "Файлы не добавлены: исходный чат больше не открыт.", Toast.LENGTH_SHORT).show()
            return
        }
        confirmOutgoingSelection(request.scope.chatId, type, uris, request)
    }

    private fun confirmOutgoingSelection(
        chatId: String,
        type: OutgoingAttachmentType,
        uris: List<android.net.Uri>,
        pickerRequest: AttachmentPickerRequest? = null
    ) {
        if (model.conversation.value?.chat?.id != chatId || uris.isEmpty()) return
        val replacement = attachmentGallery.replacement
        replacement.discardOtherChat(chatId, model.attachmentPickerScope())
        if (replacement.forChat(chatId) != null) return
        val existing = model.outgoingAttachments.value[chatId].orEmpty()
        val replacing = requiresAttachmentReplacement(existing.map { it.type }, type)
        if (!replacing) {
            val began = model.prepareOutgoingAttachments(chatId, uris, type, pickerRequest = pickerRequest)
            if (!began && pickerRequest != null)
                Toast.makeText(this, "Не удалось добавить файлы. Выберите их ещё раз.", Toast.LENGTH_SHORT).show()
            return
        }
        if (replacement.propose(chatId, type, uris, existing.mapTo(hashSetOf()) { it.id }, pickerRequest?.scope)) {
            syncAttachmentReplacementDialog()
        }
    }

    private fun syncAttachmentReplacementDialog() {
        val chatId = model.conversation.value?.chat?.id
        val replacement = attachmentGallery.replacement
        replacement.discardOtherChat(chatId, model.attachmentPickerScope())
        val proposal = replacement.forChat(chatId)
        if (displayedReplacement !== proposal) dismissAttachmentReplacementWindow()
        if (proposal == null || attachmentReplacementDialog != null || isFinishing || isDestroyed ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) return

        val message = when (proposal.type) {
            OutgoingAttachmentType.Photo -> "Заменить вложения фотографиями?"
            OutgoingAttachmentType.Video -> "Заменить вложения видео?"
            OutgoingAttachmentType.File -> "Заменить вложения документами?"
            OutgoingAttachmentType.Voice -> return
        }
        val dialog = android.app.AlertDialog.Builder(this, R.style.MimpDialog)
            .setTitle("Заменить вложения?")
            .setMessage(message)
            .setNegativeButton("Отмена") { _, _ ->
                if (displayedReplacement === proposal) replacement.cancel(proposal)
            }
            .setPositiveButton("Заменить", null)
            .create()
        attachmentReplacementDialog = dialog
        displayedReplacement = proposal
        dialog.setOnCancelListener {
            if (displayedReplacement === proposal) replacement.cancel(proposal)
        }
        dialog.setOnDismissListener {
            if (attachmentReplacementDialog === dialog) {
                attachmentReplacementDialog = null
                displayedReplacement = null
            }
        }
        dialog.show()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.apply {
            setTextColor(Palette.ink.toArgb())
            // A transient loading state is not a decision, so do not auto-dismiss this button.
            setOnClickListener {
                if (displayedReplacement !== proposal) return@setOnClickListener
                val current = model.conversation.value
                val currentChatId = current?.chat?.id
                val currentPickerScope = model.attachmentPickerScope()
                if (proposal.pickerScope != null && proposal.pickerScope != currentPickerScope) {
                    replacement.cancel(proposal)
                    dismissAttachmentReplacementWindow()
                    return@setOnClickListener
                }
                val currentIds = model.outgoingAttachments.value[proposal.chatId].orEmpty().mapTo(hashSetOf()) { it.id }
                if (currentChatId == proposal.chatId && matchesAttachmentReplacement(proposal.existingIds, currentIds) &&
                    (!proposal.canPrepare(currentPickerScope, current?.status.attachmentPickerHistory()) ||
                        proposal.chatId in model.preparingAttachmentChats.value)
                ) {
                    Toast.makeText(this@MainActivity, "Дождитесь загрузки и попробуйте ещё раз.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val confirmed = replacement.confirm(proposal, currentChatId, currentIds, currentPickerScope)
                dismissAttachmentReplacementWindow()
                if (confirmed != null) {
                    val picker = confirmed.pickerScope?.let { AttachmentPickerRequest(it, confirmed.type) }
                    val began = model.prepareOutgoingAttachments(confirmed.chatId, confirmed.selected, confirmed.type,
                        replaceExisting = true, pickerRequest = picker, expectedExistingIds = confirmed.existingIds)
                    if (!began && picker != null)
                        Toast.makeText(this@MainActivity, "Не удалось заменить вложения. Выберите файлы ещё раз.",
                            Toast.LENGTH_SHORT).show()
                } else if (currentChatId == proposal.chatId && currentIds != proposal.existingIds) {
                    Toast.makeText(this@MainActivity, "Вложения изменились. Выберите новые файлы ещё раз.", Toast.LENGTH_SHORT).show()
                }
            }
        }
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Palette.muted.toArgb())
    }

    private fun dismissAttachmentReplacementWindow() {
        val dialog = attachmentReplacementDialog ?: return
        attachmentReplacementDialog = null
        displayedReplacement = null
        dialog.setOnCancelListener(null)
        dialog.setOnDismissListener(null)
        dialog.dismiss()
    }

    private fun selectOutgoingAttachments(scope: AttachmentPickerScope, type: OutgoingAttachmentType) {
        val existing = model.outgoingAttachments.value[scope.chatId].orEmpty()
        val replacing = requiresAttachmentReplacement(existing.map { it.type }, type)
        if (attachmentSlots(existing.size, replacing) == 0) {
            Toast.makeText(this, "Максимум 10 вложений", Toast.LENGTH_SHORT).show()
            return
        }
        launchOutgoingAttachmentPicker(scope, type)
    }

    private fun launchOutgoingAttachmentPicker(
        scope: AttachmentPickerScope,
        type: OutgoingAttachmentType
    ) {

        if (
            galleryPermissionPending ||
            exportingFile ||
            pendingAttachmentPicker != null ||
            attachmentGallery.replacement.forChat(scope.chatId) != null ||
            type == OutgoingAttachmentType.Voice ||
            model.attachmentPickerScope() != scope
        ) return

        pendingAttachmentPicker = AttachmentPickerRequest(scope, type)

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

                OutgoingAttachmentType.Video -> outgoingVideoPicker.launch(arrayOf("video/mp4"))
                OutgoingAttachmentType.Voice -> error("Voice drafts do not use a system picker")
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

            pendingAttachmentPicker = null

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

    private val exportingFile: Boolean get() = attachmentExport.busy

    private val documentExportLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val destination = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
            // Capture the flow, not this Activity, in the retained writer's snapshot check.
            val screenState = model.state
            val archiveEnabled = model.showDeletedMessages
            val archiveSnapshot = model.deletedMessagePreviews
            attachmentExport.pickerReturned(destination, {
                val snapshot = archiveSnapshot.value
                snapshot.generation.takeIf { archiveEnabled.value && snapshot.owner != null &&
                    snapshot.owner == screenState.value.localAccountId }
            }) { screenState.value.hasExportSnapshot }
        }

    internal fun saveAttachment(
        downloaded:
            AttachmentFileLoader.DownloadedFile,
        archiveGeneration: Long? = null
    ) {

        if (
            exportingFile ||
            pendingAttachmentPicker != null ||
            galleryPermissionPending ||
            !model.state.value.hasExportSnapshot
        ) return

        if (
            !downloaded.file.isFile ||
            downloaded.file.length() !=
                downloaded.size
        ) {
            if (archiveGeneration == null) model.invalidateMissingDownloadedFile(downloaded)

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

        val request = attachmentExport.begin(downloaded, archiveGeneration) ?: return
        launchExport(request, mime, downloaded.displayName, downloaded.file.takeIf { archiveGeneration == null })
    }

    internal fun savePhoto(photo: PhotoExport) {
        if (exportingFile || pendingAttachmentPicker != null || galleryPermissionPending ||
            !model.state.value.hasExportSnapshot || isFinishing || isDestroyed
        ) return
        val request = attachmentExport.begin(photo) ?: return
        launchExport(request, photo.mime, photo.name, null)
    }

    private fun launchExport(
        request: AttachmentExportRequest.Ticket<AttachmentExportViewModel.Source>,
        mime: String, name: String, cachedDocument: java.io.File?
    ) {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            putExtra(Intent.EXTRA_TITLE, name)
        }
        try {
            if (cachedDocument != null) MediaCache.documents(applicationContext).retain(cachedDocument)
            documentExportLauncher.launch(intent)

            NetDiagnostics.write(
                "FILE_EXPORT PICKER_OPEN"
            )

        } catch (_: Exception) {

            attachmentExport.launchFailed(request)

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

    private fun resetWithAttachmentExport() {
        attachmentExport.accountReset()
        model.reset()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val screenState = model.state
        attachmentExport.observeSnapshot(screenState.value.hasExportSnapshot)
        lifecycleScope.launch {
            screenState.map { it.hasExportSnapshot }.distinctUntilChanged().collect(attachmentExport::observeSnapshot)
        }
        pendingAttachmentPicker = AttachmentPickerRequest.restore(
            savedInstanceState?.getStringArrayList("mica.pending_attachment_picker")
        )
        // Check the new Activity's permission before rendering a retained gallery opening.
        refreshGalleryAccess()
        VoiceDraft.clearAbandoned(applicationContext)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setContent { MimpTheme {
            val screen by model.state.collectAsStateWithLifecycle()
            val conversation by model.conversation.collectAsStateWithLifecycle()
            val mediaAccess by galleryAccess.collectAsStateWithLifecycle()
            val mediaAccessRevision by galleryAccessRevision.collectAsStateWithLifecycle()
            val uploadProgress by model.uploadProgress.collectAsStateWithLifecycle()
            val ghostMode by model.ghostMode.collectAsStateWithLifecycle()
            val showDeletedMessages by model.showDeletedMessages.collectAsStateWithLifecycle()
            val updateState by appUpdates.state.collectAsStateWithLifecycle()
            val deletedMessagePreviews by model.deletedMessagePreviews.collectAsStateWithLifecycle()
            val pollSubmissions by model.pollSubmissions.collectAsStateWithLifecycle()
            val pollDrafts by model.pollDrafts.collectAsStateWithLifecycle()
            val pendingReactions by model.pendingReactions.collectAsStateWithLifecycle()

            val outgoingAttachments by
                model.outgoingAttachments
                    .collectAsStateWithLifecycle()

            val preparingAttachmentChats by
                model.preparingAttachmentChats
                    .collectAsStateWithLifecycle()
            val navigationState = rememberSaveableStateHolder()
            LaunchedEffect(conversation?.chat?.id, model.deliveryConversationInstance, screen.localAccountId) {
                attachmentGallery.keepOnly(conversation?.chat?.id)
                syncAttachmentReplacementDialog()
            }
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
                        .background(Palette.canvas),
                    transitionSpec = {
                        if (targetState) {
                            (
                                slideInHorizontally(
                                    initialOffsetX = { it / 5 },
                                    animationSpec = tween(
                                        Motion.screen,
                                        easing = FastOutSlowInEasing
                                    )
                                ) + fadeIn(tween(Motion.normal))
                            ).togetherWith(
                                slideOutHorizontally(
                                    targetOffsetX = { -it / 12 },
                                    animationSpec = tween(Motion.screen)
                                ) + fadeOut(tween(Motion.quick))
                            )
                        } else {
                            (
                                slideInHorizontally(
                                    initialOffsetX = { -it / 12 },
                                    animationSpec = tween(
                                        Motion.screen,
                                        easing = FastOutSlowInEasing
                                    )
                                ) + fadeIn(tween(Motion.normal))
                            ).togetherWith(
                                slideOutHorizontally(
                                    targetOffsetX = { it / 5 },
                                    animationSpec = tween(Motion.screen)
                                ) + fadeOut(tween(Motion.quick))
                            )
                        }
                    },
                    label = "mica-navigation"
                ) { showConversation ->

                    if (showConversation) {
                        val active = opened ?: previousConversation

                        if (active != null) {
                            val pollTarget = model.pollDraftTarget(active.chat.id)
                            val deliveryAccountId = screen.localAccountId
                            val deliveryInstance = model.deliveryConversationInstance
                            val reactionScope = model.reactionScope(screen)
                            val composerScope = active.composerScope(deliveryInstance)
                            val replyTarget = active.reply?.let { ReplyTargetIntent(active.chat.id, it.id) }
                            val deleteScope = model.renderedDeleteScope(active, deliveryAccountId, screen.sessionEpoch)
                            val pickerScope = model.attachmentPickerScope()?.takeIf { model.conversation.value === active }
                            ConversationScreen(
                                state = active,
                                deliveryAccountId = deliveryAccountId,
                                deliveryConversationInstance = deliveryInstance,
                                connection = screen.connection,
                                fileTransfers =
                                    model.fileTransferStates
                                        .collectAsState().value,
                                onBack = model::closeChat,
                                onRetry = model::retryHistory,
                                onLoadOlder = model::loadOlder,
                                onDraftChange = { text, hint ->
                                    model.updateComposerDraft(composerScope, text, hint)
                                },
                                onInsertEmoji = model::insertComposerEmojiForDraft,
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
                                deletedMessagePreviews = remember(showDeletedMessages, deletedMessagePreviews, active.chat.id, screen.localAccountId) {
                                    if (!showDeletedMessages || deletedMessagePreviews.owner != screen.localAccountId) emptyMap()
                                    else deletedMessagePreviews.rows.filter { it.chatId == active.chat.id }.associateBy { it.messageId }
                                },
                                onArchivedAttachment = { messageId, attachment ->
                                    if (opened?.chat?.id == active.chat.id) lifecycleScope.launch {
                                        val generation = model.deletedMessagePreviews.value.generation
                                        val file = model.archivedAttachment(active.chat.id, messageId, attachment)
                                        if (model.conversation.value?.chat?.id != active.chat.id ||
                                            model.deletedMessagePreviews.value.generation != generation) return@launch
                                        if (file != null) saveAttachment(file, generation)
                                        else Toast.makeText(this@MainActivity, "Сохранённая копия недоступна", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                screenActive =
                                    opened?.chat?.id == active.chat.id,
                                onAcknowledgeUnconfirmed =
                                    model::acknowledgeUnconfirmed,
                                galleryAccess = mediaAccess,
                                galleryAccessRevision = mediaAccessRevision,
                                attachmentGallery = attachmentGallery,
                                onGalleryPermission = ::requestGalleryAccess,
                                onSelectPhotos = { uris ->
                                    confirmOutgoingSelection(active.chat.id, OutgoingAttachmentType.Photo, uris)
                                },
                                onSelectAttachment = { type ->
                                    pickerScope?.let { selectOutgoingAttachments(it, type) }
                                },
                                onVoiceReady = { clip -> model.stageVoice(active.chat.id, clip) },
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
                                onReply = { msg -> model.beginReply(active.chat.id, deliveryInstance, msg.id) },
                                onEdit = { msg -> model.beginEdit(active.chat.id, deliveryInstance, msg.id) },
                                onCancelMode = { model.cancelComposerMode(composerScope) },
                                deleteScope = deleteScope,
                                onDeleteMessages = model::deleteMessages,
                                forwardScope = model.renderedForwardScope(active, deliveryAccountId, deliveryInstance),
                                onForwardMessages = model::forwardMessages,
                                catalog = model.messageCatalog,
                                pendingReactionIds = remember(pendingReactions, reactionScope, active.chat.id) {
                                    pendingReactions.pendingReactionIds(reactionScope, active.chat.id)
                                },
                                onReact = { messageId, emoji ->
                                    reactionScope != null &&
                                        model.react(ReactionActionKey(reactionScope, active.chat.id, messageId), deliveryInstance, emoji)
                                },
                                onSendSticker = { sticker -> model.sendSticker(active.chat.id, deliveryInstance, replyTarget, sticker) },
                                onMarks = { marks ->
                                    model.updateComposerMarks(composerScope, marks)
                                },
                                onPin = model::pinMessage,
                                onOptions = { options ->
                                    if (model.deliveryConversationInstance == deliveryInstance &&
                                        model.conversation.value?.chat?.id == active.chat.id &&
                                        model.state.value.localAccountId == deliveryAccountId
                                    ) model.sendWithOptions(active.chat.id, deliveryInstance, replyTarget, options)
                                },
                                pollSubmission = pollSubmissions[active.chat.id] ?: PollSubmission.Editing,
                                pollDraftAvailable = pollTarget != null,
                                pollDraft = pollTarget?.let(pollDrafts::draftFor) ?: PollDraft(),
                                currentPollDraft = {
                                    pollTarget?.takeIf { model.pollDraftTarget(active.chat.id) == it }?.let {
                                        model.pollDrafts.value.draftFor(it) ?: PollDraft()
                                    }
                                },
                                onUpdatePollDraft = { change -> pollTarget?.let { model.updatePollDraft(it, change) } },
                                onDiscardPollDraft = { pollTarget?.let(model::discardPollDraft) == true },
                                onPoll = { expected, poll ->
                                    val target = pollTarget
                                    if (target != null && model.pollDraftTarget(active.chat.id) == target &&
                                        model.pollDrafts.value.draftFor(target) == expected
                                    ) model.sendPoll(active.chat.id, deliveryInstance, replyTarget, poll)
                                },
                                onClearPollSubmission = {
                                    if (pollTarget != null && model.pollDraftTarget(active.chat.id) == pollTarget)
                                        model.clearPollSubmission(active.chat.id)
                                },
                                onSend = { model.sendCurrentMessage(composerScope, replyTarget) }
                            )
                        }
                    } else {
                        navigationState.SaveableStateProvider("chat-list") {
                            ChatListScreen(
                                screen,
                                ::resetWithAttachmentExport,
                                model::openChat, ghostMode, model::setGhostMode,
                                showDeletedMessages, model::setShowDeletedMessages,
                                currentAppVersion = appUpdates.currentVersion,
                                updateState = updateState,
                                onCheckUpdate = appUpdates::check,
                                onDownloadUpdate = appUpdates::download,
                                onCancelUpdate = appUpdates::cancelDownload,
                                onInstallUpdate = ::openAppUpdate,
                                passwordSetup = { model.passwordSetup(screen) }
                            )
                        }
                    }
                }

                LaunchedEffect(opened?.chat?.id) {
                    if (opened == null) {
                        kotlinx.coroutines.delay(190)

                        if (model.conversation.value == null) {
                            previousConversation = null
                        }
                    }
                }
            } else {
                AuthorizationScreen(screen, model::submit, model::resendCode, model::retry, ::resetWithAttachmentExport)
            }
        }
        }
    }

    private fun openAppUpdate() {
        lifecycleScope.launch {
            val launch = appUpdates.prepareInstall() ?: return@launch
            if (isFinishing || isDestroyed ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
            try {
                startActivity(launch)
            } catch (_: android.content.ActivityNotFoundException) {
                appUpdates.installUnavailable()
            } catch (_: SecurityException) {
                appUpdates.installUnavailable()
            }
        }
    }

    override fun onResume() {

        super.onResume()
        model.revalidateActiveDownloadedFiles()
        appUpdates.refreshInstallPermission()

        refreshGalleryAccess()
        galleryAccessRevision.value++
        syncAttachmentReplacementDialog()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingAttachmentPicker?.let {
            outState.putStringArrayList("mica.pending_attachment_picker", it.save())
        }
    }

    override fun onStart() {
        super.onStart()
        model.start()
    }

    override fun onDestroy() {
        // Disposing this window must not cancel the retained decision during configuration changes.
        dismissAttachmentReplacementWindow()
        super.onDestroy()
    }

    override fun onStop() {

        if (!isChangingConfigurations) {

            if (model.state.value.hasExportSnapshot && attachmentExport.keepsSession()) {

                NetDiagnostics.write(
                    "LIFECYCLE STOP_DEFERRED FILE_EXPORT"
                )

            } else if (pendingAttachmentPicker != null) {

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
