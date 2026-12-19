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
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val model: ChatsViewModel by viewModels()
    private val attachmentGallery: AttachmentGalleryViewModel by viewModels()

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

    private var pendingAttachmentPicker: AttachmentPickerRequest? = null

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
        val chatId = request.resultChat(model.conversation.value?.chat?.id) ?: return
        if (uris.isNotEmpty()) confirmOutgoingSelection(chatId, type, uris)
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
            OutgoingAttachmentType.Photo -> "Заменить вложения фотографиями?"
            OutgoingAttachmentType.Video -> "Заменить вложения видео?"
            OutgoingAttachmentType.File -> "Заменить вложения документами?"
            OutgoingAttachmentType.Voice -> return
        }
        val dialog = android.app.AlertDialog.Builder(this, R.style.MimpDialog)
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
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(Palette.ink.toArgb())
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(Palette.muted.toArgb())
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
            pendingAttachmentPicker != null ||
            type == OutgoingAttachmentType.Voice ||
            model.conversation.value?.chat?.id != chatId
        ) return

        pendingAttachmentPicker = AttachmentPickerRequest(chatId, type)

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
            pendingAttachmentPicker != null ||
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
            val pollSubmissions by model.pollSubmissions.collectAsStateWithLifecycle()

            val outgoingAttachments by
                model.outgoingAttachments
                    .collectAsStateWithLifecycle()

            val preparingAttachmentChats by
                model.preparingAttachmentChats
                    .collectAsStateWithLifecycle()
            val navigationState = rememberSaveableStateHolder()
            LaunchedEffect(conversation?.chat?.id) {
                attachmentGallery.keepOnly(conversation?.chat?.id)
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
                                attachmentGallery = attachmentGallery,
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
                                pollSubmission = pollSubmissions[active.chat.id] ?: PollSubmission.Editing,
                                onPoll = { poll -> model.sendPoll(active.chat.id, poll) },
                                onClearPollSubmission = { model.clearPollSubmission(active.chat.id) },
                                onSend = model::sendCurrentMessage
                            )
                        }
                    } else {
                        navigationState.SaveableStateProvider("chat-list") {
                            ChatListScreen(
                                screen,
                                model::reset,
                                model::openChat, ghostMode, model::setGhostMode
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
                AuthorizationScreen(screen, model::submit, model::retry, model::reset)
            }
        }
        }
    }

    override fun onResume() {

        super.onResume()

        refreshGalleryAccess()
        galleryAccessRevision.value++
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

    override fun onStop() {

        if (!isChangingConfigurations) {

            if (exportingFile) {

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
