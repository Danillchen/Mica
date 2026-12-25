package mica.android

import mica.network.ChatAttachments
import mica.network.ChatAttachment
import mica.network.ChatFileDownload

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mica.network.*
import mica.protocol.Value

internal enum class Connection(val title: String) {
    Connecting("Подключение…"), Restoring("Восстановление…"), Syncing("Обновление…"),
    Authorizing("Авторизация"), AuthorizationRequired("Требуется авторизация"),
    Reconnecting("Переподключение…"), Offline("Нет соединения"), Failed("Ошибка соединения"), Ready(MicaApplication.NAME)
}

internal class ForwardSubmission(ids: Set<String>) {
    private val updates = MutableStateFlow(ForwardDispatchPhase.Queued)
    val phase = updates.asStateFlow()
    val attempt = ForwardDispatchAttempt(ids) { updates.value = it }
}

internal fun ConversationStatus?.attachmentPickerHistory(): AttachmentPickerHistory = when (this) {
    ConversationStatus.Ready -> AttachmentPickerHistory.Ready
    ConversationStatus.Error -> AttachmentPickerHistory.Failed
    ConversationStatus.Loading, null -> AttachmentPickerHistory.Unavailable
}

internal enum class AuthForm { Phone, Code, Password }
internal data class Chat(
    val id: String,
    val title: String,
    val time: String,
    val unread: Int? = null,
    val pinned: Boolean = false,
    val preview: String? = null,
    val avatarUrl: String? = null,
    val isSelf: Boolean = false,
    val messageTime: Long? = null,
    val lastMessageId: String? = null,
    val unreadLowerBound: Boolean = false,
    val members: Map<String, String> = emptyMap(),
    val pinnedMessage: MessagePin? = null,
    val kind: ChatKind = ChatKind.UNKNOWN
)
internal data class ChatScreen(
    val connection: Connection = Connection.Connecting,
    val chats: List<Chat> = emptyList(),
    val form: AuthForm? = null,
    val error: String? = null,
    val resetAvailable: Boolean = false,
    val hasSnapshot: Boolean = false,
    val sessionEpoch: Long = 0L,
    val retryable: Boolean = false,
    val localAccountId: String? = null,
    val passwordEnabled: Boolean = false,
    val resendAt: Long? = null
)

internal interface SessionVault {
    fun load(): ByteArray?
    fun save(token: ByteArray)
    fun clear()
}

internal class ChatRepository(
    private val vault: () -> SessionVault,
    private val checkRelease: (force: Boolean) -> Unit = {},
    private val createNetwork: () -> Network
) {
    private class Prompt(val form: AuthForm, val challenge: CodeChallenge?) {
        val resendAt = challenge?.takeIf { it.canResend }?.let {
            android.os.SystemClock.elapsedRealtime() + it.delayMillis
        }
        val values = ArrayBlockingQueue<CharArray>(1)
    }

    val catalog = MessageCatalog(::mutateMessage, ::readChatFeature)
    private val stateFlow = MutableStateFlow(ChatScreen())
    val state = stateFlow.asStateFlow()

    private val reactionFlow = MutableSharedFlow<ReactionEvent>(extraBufferCapacity = 32)
    val reactions = reactionFlow.asSharedFlow()
    private val conversationEventsFlow =
        MutableSharedFlow<ConversationEvent>(
            extraBufferCapacity = 64
        )

    val conversationEvents =
        conversationEventsFlow.asSharedFlow()

    private val owner = Mutex()
    private val waiting = AtomicReference<Prompt?>()
    @Volatile private var network: Network? = null
    @Volatile private var ownUserId: java.math.BigInteger? = null

    private var enrollment: PasswordSetup? = null
    val passwordInProgress get() = enrollment?.inProgress == true

    fun passwordSetup(screen: ChatScreen): PasswordSetup? {
        val active = network ?: return null
        fun current(): Boolean {
            val now = stateFlow.value
            return network === active && active.state == ConnectionState.OPEN && now.connection == Connection.Ready &&
                now.localAccountId != null && now.localAccountId == screen.localAccountId &&
                now.sessionEpoch == screen.sessionEpoch && !now.passwordEnabled
        }
        if (!current() || passwordInProgress) return null
        enrollment?.close()
        return PasswordSetup(::current, {
            stateFlow.update { if (current()) it.copy(passwordEnabled = true) else it }
        }) { opcode, body ->
            runInterruptible(Dispatchers.IO) {
                check(current())
                active.request(opcode, body, 15_000).get(16, TimeUnit.SECONDS)
            }
        }.also { enrollment = it }
    }

    private val fileResolveLock = Mutex()

    private val uploadLock = Mutex()

    private val uploadWaiters =
        java.util.concurrent.ConcurrentHashMap<
            Pair<Network, java.math.BigInteger>,
            CompletableDeferred<Unit>
        >()

    private val mediaWaiters = java.util.concurrent.ConcurrentHashMap<
        Pair<Network, java.math.BigInteger>, CompletableDeferred<Unit>>()

    private fun uploadReady(
        active: Network,
        packet: mica.protocol.Packet
    ) {

        if (packet.opcode == ChatUpload.READY_OPCODE) {
            val fields = (packet.body as? Value.Object)?.fields ?: return
            val id = (fields["videoId"] ?: fields["audioId"]).chatNumericId()
            if (id != null && "error" !in fields) mediaWaiters[active to id]?.complete(Unit)
        }
        val fileId =
            ChatUpload.readyFileId(packet)
                ?: return

        uploadWaiters[
            active to fileId
        ]?.complete(Unit)
    }

    private suspend fun uploadRequest(
        active: Network,
        opcode: Int,
        body: Value.Object = ChatUpload.requestBody()
    ): mica.protocol.Packet =
        runInterruptible(Dispatchers.IO) {

            check(network === active)
            check(
                active.state ==
                    ConnectionState.OPEN
            )

            val pending = active.request(
                opcode,
                            body,
            10000
            )

            try {

                pending.get(
                    11,
                    TimeUnit.SECONDS
                )

            } catch (error: Exception) {

                pending.cancel(false)
                reconnectOnTimeout(active, error)
                throw error
            }
        }

    suspend fun sendWithAttachments(
        context: Context,
        chat: Chat,
        text: String,
        attachments: List<OutgoingAttachment>,
        onProgress: (Float, Boolean) -> Unit,
        onSending: () -> Unit,
        replyId: java.math.BigInteger? = null,
        marks: List<TextMark> = emptyList(),
        delivery: Delivery = Delivery(),
        dispatchAllowed: () -> Boolean = { true }
    ): MessageSendResult {
        if (!dispatchAllowed()) return MessageSendResult(SendState.REJECTED)
        val active = network ?: throw java.io.IOException()
        val account = ownUserId
        fun checkConnection() {
            if (network !== active || ownUserId != account ||
                stateFlow.value.connection != Connection.Ready ||
                active.state != ConnectionState.OPEN
            ) throw java.io.IOException()
        }

        val total = attachments.sumOf {
            requireNotNull(it.size).also { size ->
                require(OutgoingAttachmentLimits.acceptsSize(it.type, size))
            }
        }
        require(ChatSend.validContent(text, attachments.size) &&
            attachments.size in 1..OutgoingAttachmentLimits.MAX_ATTACHMENTS &&
            attachments.map { it.type }.distinct().size == 1 &&
            total <= OutgoingAttachmentLimits.MAX_TOTAL_BYTES)

        val uploaded = uploadLock.withLock {
            if (!dispatchAllowed()) return MessageSendResult(SendState.REJECTED)
            checkConnection()
            withUploadConnection(::checkConnection) {
                var completed = 0L
                attachments.map { attachment ->
                    checkConnection()
                    val offset = completed
                    val progress: (Long, Long) -> Unit = { bytes, _ ->
                        onProgress((offset + bytes).toFloat() / total, false)
                    }
                    val payload = when (attachment.type) {
                        OutgoingAttachmentType.Photo -> {
                            val target = checkNotNull(ChatUpload.photoTarget(
                                uploadRequest(active, ChatUpload.PHOTO_OPCODE)
                            ))
                            val response = OutgoingAttachmentUploader.upload(
                                context, attachment, target.url, setOf("iu.oneme.ru"), progress
                            )
                            ChatUpload.photoAttachment(
                                OutgoingAttachmentUploader.photoToken(target.url, response.body)
                            )
                        }
                        OutgoingAttachmentType.Video, OutgoingAttachmentType.Voice -> {
                            val voice = attachment.type == OutgoingAttachmentType.Voice
                            val clip = attachment.recording
                            require(if (voice) clip != null && text.isEmpty() && attachments.size == 1
                                else clip == null && attachment.mimeType == "video/mp4")
                            val target = checkNotNull(ChatUpload.mediaTarget(
                                uploadRequest(active, ChatUpload.MEDIA_OPCODE, ChatUpload.mediaRequest(voice))))
                            val key = active to target.id
                            val signal = CompletableDeferred<Unit>()
                            check(mediaWaiters.putIfAbsent(key, signal) == null)
                            try {
                                val hosts = if (voice) setOf("au2.oneme.ru", "au.oneme.ru") else setOf("omu.okcdn.ru")
                                OutgoingAttachmentUploader.upload(context, attachment, target.url, hosts, progress)
                                onProgress((offset + requireNotNull(attachment.size)).toFloat() / total, true)
                                // Some voice uploads are ready without a separate processing event.
                                withTimeoutOrNull(if (voice) 1_500L else 7_000L) { signal.await() }
                                checkConnection()
                                ChatUpload.mediaAttachment(target, clip?.duration, clip?.wave)
                            } finally {
                                mediaWaiters.remove(key, signal)
                                signal.cancel()
                            }
                        }
                        OutgoingAttachmentType.File -> {
                            val target = checkNotNull(ChatUpload.fileTarget(
                                uploadRequest(active, ChatUpload.FILE_OPCODE)
                            ))
                            val ready = CompletableDeferred<Unit>()
                            val key = active to target.fileId
                            check(uploadWaiters.putIfAbsent(key, ready) == null)
                            try {
                                OutgoingAttachmentUploader.upload(
                                    context, attachment, target.url, setOf("fu2.oneme.ru"), progress
                                )
                                onProgress((offset + requireNotNull(attachment.size)).toFloat() / total, true)
                                check(withTimeoutOrNull(60_000) { ready.await(); true } == true)
                                ChatUpload.fileAttachment(target.fileId)
                            } finally {
                                uploadWaiters.remove(key, ready)
                                ready.cancel()
                            }
                        }
                    }
                    completed += requireNotNull(attachment.size)
                    payload
                }
            }
        }
        currentCoroutineContext().ensureActive()
        checkConnection()
        return sendText(chat, text, uploaded, active, onSending, replyId, marks = marks, delivery = delivery,
            dispatchAllowed = dispatchAllowed)
    }

    suspend fun resolveFileDownload(
        chat: Chat,
        message: ConversationMessage,
        attachment: ChatAttachment.File
    ): ChatFileDownload.DownloadInfo? =
        fileResolveLock.withLock {

            if (message.removed) {
                return@withLock null
            }

            val belongsToMessage =
                message.attachments.any {
                    it is ChatAttachment.File &&
                        it.id == attachment.id
                }

            if (!belongsToMessage) {
                return@withLock null
            }

            val chatId =
                chat.id.toBigIntegerOrNull()
                    ?: return@withLock null

            val messageId =
                message.id.toBigIntegerOrNull()
                    ?.takeIf { it.signum() > 0 }
                    ?: return@withLock null

            val active = network
                ?: return@withLock null

            if (
                stateFlow.value.connection !=
                    Connection.Ready ||
                active.state != ConnectionState.OPEN
            ) {
                return@withLock null
            }

            try {

                runInterruptible(Dispatchers.IO) {

                    if (
                        network !== active ||
                        active.state !=
                            ConnectionState.OPEN
                    ) {
                        return@runInterruptible null
                    }

                    NetDiagnostics.write(
                        "FILE_RESOLVE REQUEST"
                    )

                    val pending = active.request(
                        ChatFileDownload.OPCODE,
                        ChatFileDownload.requestBody(
                            chatId = chatId,
                            messageId = messageId,
                            fileId = attachment.id
                        ),
                        10000
                    )

                    val reply = try {

                        pending.get(
                            11,
                            TimeUnit.SECONDS
                        )

                    } catch (error: Exception) {

                        pending.cancel(false)

                        if (
                            error is InterruptedException
                        ) {
                            Thread.currentThread()
                                .interrupt()
                        }

                        throw error
                    }

                    if (network !== active) {
                        return@runInterruptible null
                    }

                    val fields =
                        (reply.body as? Value.Object)
                            ?.fields.orEmpty()

                    val knownFields = setOf(
                        "url",
                        "downloadUrl",
                        "fileId",
                        "name",
                        "size",
                        "expires",
                        "expiresAt",
                        "token",
                        "error",
                        "code",
                        "message",
                        "file"
                    )

                    val schema = fields.entries
                        .sortedBy { it.key }
                        .take(32)
                        .joinToString(",") { entry ->

                            val key =
                                if (
                                    entry.key in
                                    knownFields
                                ) {
                                    entry.key
                                } else {
                                    "otherField"
                                }

                            val type =
                                when (entry.value) {
                                    is Value.Text ->
                                        "Text"

                                    is Value.Integer ->
                                        "Integer"

                                    is Value.Object ->
                                        "Object"

                                    is Value.Array ->
                                        "Array"

                                    is Value.Bool ->
                                        "Bool"

                                    Value.Nil ->
                                        "Nil"

                                    else ->
                                        "Other"
                                }

                            "$key:$type"
                        }

                    NetDiagnostics.write(
                        "FILE_RESOLVE_SCHEMA " +
                            "opcode=${reply.opcode} " +
                            "command=${reply.command} " +
                            "fields=[$schema]"
                    )

                    val result =
                        ChatFileDownload.result(reply)

                    if (result == null) {

                        NetDiagnostics.write(
                            "FILE_RESOLVE UNCONFIRMED"
                        )

                        return@runInterruptible null
                    }

                    val host = runCatching {
                        java.net.URI(result.url).host
                            ?.lowercase(
                                java.util.Locale.ROOT
                            )
                    }.getOrNull()

                    if (
                        host != null &&
                        host.length <= 253 &&
                        host.matches(
                            Regex("[a-z0-9.-]+")
                        )
                    ) {

                        NetDiagnostics.write(
                            "FILE_RESOLVE_HOST host=$host"
                        )
                    }

                    NetDiagnostics.write(
                        "FILE_RESOLVE ACCEPTED"
                    )

                    result
                }

            } catch (error: CancellationException) {

                throw error

            } catch (_: Exception) {

                NetDiagnostics.write(
                    "FILE_RESOLVE FAILED"
                )

                null
            }
        }

    private val readLock = Mutex()

    private val unreadRevisions =
        java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val unreadStateLock = Any()

    private val observedReadMarks =
        mutableMapOf<
            Pair<String, java.math.BigInteger>,
            Long
        >()


    private fun applyReadEvent(
        event: ReadEvent
    ) {
        synchronized(unreadStateLock) {

            val current = stateFlow.value

            if (
                current.connection != Connection.Ready
            ) return

            if (
                current.chats.none {
                    it.id == event.chatId
                }
            ) return

            val mark = event.mark

            if (
                mark != null &&
                mark > 0 &&
                event.setAsUnread == false
            ) {
                val key =
                    event.chatId to event.userId

                val previous =
                    observedReadMarks[key] ?: 0L

                if (mark > previous) {

                    if (
                        key !in observedReadMarks &&
                        observedReadMarks.size >= 4096
                    ) {
                        observedReadMarks.remove(
                            observedReadMarks.keys.first()
                        )
                    }

                    observedReadMarks[key] = mark
                }
            }

            if (event.ownRead) {

                unreadRevisions[event.chatId] =
                    unreadRevision(event.chatId) + 1L

                stateFlow.update { latest ->
                    if (
                        latest.connection != Connection.Ready
                    ) {
                        latest
                    } else {
                        latest.copy(
                            chats = latest.chats.map { chat ->
                                if (chat.id == event.chatId) {
                                    chat.copy(
                                        unread = event.unread,
                                        unreadLowerBound = false
                                    )
                                } else {
                                    chat
                                }
                            }
                        )
                    }
                }

                NetDiagnostics.write(
                    "CHAT_READ EVENT_OWN"
                )

                NetDiagnostics.write(
                    if (event.unread != null)
                        "CHAT_UNREAD EVENT_SYNC"
                    else
                        "CHAT_UNREAD INVALIDATED"
                )

            } else {

                NetDiagnostics.write(
                    "CHAT_READ EVENT_PEER"
                )
            }
        }
    }

    private fun unreadRevision(chatId: String): Long =
        unreadRevisions[chatId] ?: 0L

    private fun updateUnreadFromServer(
        chatId: String,
        unread: java.math.BigInteger,
        expectedRevision: Long
    ) {
        val count = unread
            .coerceAtMost(Int.MAX_VALUE.toBigInteger())
            .toInt()

        synchronized(unreadStateLock) {
            if (
                unreadRevision(chatId) != expectedRevision
            ) {
                NetDiagnostics.write(
                    "CHAT_UNREAD STALE_RESPONSE"
                )
                return
            }

            stateFlow.update { current ->
                if (
                    current.connection != Connection.Ready
                ) {
                    current
                } else {
                    current.copy(
                        chats = current.chats.map { chat ->
                            if (chat.id == chatId) {
                                chat.copy(
                                    unread = count,
                                    unreadLowerBound = false
                                )
                            } else {
                                chat
                            }
                        }
                    )
                }
            }

            NetDiagnostics.write(
                "CHAT_UNREAD SERVER_SYNC count=$count"
            )
        }
    }

    suspend fun markMessageRead(
        chat: Chat,
        message: ConversationMessage
    ): ChatRead.Mark? = readLock.withLock {

        // Privacy gate: never send a read receipt
        // while Ghost Mode is enabled.

        if (!PrivacySettings.allowsReadReceipts()) {
            NetDiagnostics.write(
                "CHAT_READ BLOCKED_GHOST_MODE"
            )

            return@withLock null
        }

        if (
            message.removed ||
            message.outgoing ||
            message.time == null
        ) {
            return@withLock null
        }

        val chatId = chat.id.toBigIntegerOrNull()
            ?: return@withLock null

        val messageId =
            message.id.toBigIntegerOrNull()
                ?.takeIf { it.signum() > 0 }
                ?: return@withLock null

        val active = network
            ?: return@withLock null

        if (
            stateFlow.value.connection != Connection.Ready ||
            active.state != ConnectionState.OPEN
        ) {
            return@withLock null
        }

        try {
            runInterruptible(Dispatchers.IO) {

                if (
                    network !== active ||
                    active.state != ConnectionState.OPEN
                ) {
                    return@runInterruptible null
                }

                // Check privacy again immediately
                // before creating the network request.

                if (!PrivacySettings.allowsReadReceipts()) {
                    NetDiagnostics.write(
                        "CHAT_READ BLOCKED_GHOST_MODE"
                    )

                    return@runInterruptible null
                }

                val revision = unreadRevision(chat.id)

                val pending =
                    PrivacySettings.withReadReceiptPermission {
                        active.request(
                            ChatRead.OPCODE,
                            ChatRead.requestBody(
                                chatId,
                                messageId,
                                System.currentTimeMillis()
                            ),
                            10000
                        )
                    } ?: run {
                        NetDiagnostics.write(
                            "CHAT_READ BLOCKED_GHOST_MODE"
                        )

                        return@runInterruptible null
                    }

                val reply = try {
                    pending.get(
                        11,
                        TimeUnit.SECONDS
                    )
                } catch (error: Exception) {
                    pending.cancel(false)

                    if (error is InterruptedException) {
                        Thread.currentThread().interrupt()
                    }

                    throw error
                }

                val result = ChatRead.result(reply)

                if (
                    result != null &&
                    network === active
                ) {
                    updateUnreadFromServer(
                        chatId = chat.id,
                        unread = result.unread,
                        expectedRevision = revision
                    )
                }

                NetDiagnostics.write(
                    if (result != null)
                        "CHAT_READ ACCEPTED"
                    else
                        "CHAT_READ UNCONFIRMED"
                )

                result
            }

        } catch (error: CancellationException) {
            throw error

        } catch (_: Exception) {
            NetDiagnostics.write(
                "CHAT_READ UNCONFIRMED"
            )

            null
        }
    }

    private val sendLock = Mutex()

    private val sendCid =
        java.util.concurrent.atomic.AtomicLong(
            System.currentTimeMillis()
        )

    suspend fun sendText(
        chat: Chat,
        text: String,
        attachments: List<Value.Object> = emptyList(),
        expectedNetwork: Network? = null,
        onSending: () -> Unit = {},
        replyId: java.math.BigInteger? = null,
        forwardFrom: Pair<java.math.BigInteger, java.math.BigInteger>? = null,
        marks: List<TextMark> = emptyList(),
        delivery: Delivery = Delivery(),
        onDispatchAttempt: () -> Boolean = { true },
        dispatchAllowed: () -> Boolean = { true }
    ): MessageSendResult = sendLock.withLock {

        if (
            chat.kind !in setOf(
                ChatKind.DIALOG,
                ChatKind.GROUP
            ) ||
            (forwardFrom == null && !ChatSend.validContent(text, attachments.size))
        ) {
            return@withLock MessageSendResult(SendState.REJECTED)
        }

        val active = network
            ?: return@withLock MessageSendResult(SendState.REJECTED)

        if (
            !dispatchAllowed() || (expectedNetwork != null && active !== expectedNetwork) ||
            stateFlow.value.connection != Connection.Ready ||
            active.state != ConnectionState.OPEN
        ) {
            return@withLock MessageSendResult(SendState.REJECTED)
        }

        val chatId = chat.id.toBigIntegerOrNull()
            ?: return@withLock MessageSendResult(SendState.REJECTED)

        var submitted = false
        val cid = -sendCid.updateAndGet { previous ->
            maxOf(
                previous + 1,
                System.currentTimeMillis()
            )
        }

        onSending()
        try {
            runInterruptible(Dispatchers.IO) {

                if (
                    !dispatchAllowed() || network !== active ||
                    active.state != ConnectionState.OPEN
                ) {
                    return@runInterruptible MessageSendResult(SendState.REJECTED)
                }

                if (delivery.whenMillis != null && delivery.whenMillis <= System.currentTimeMillis()) {
                    return@runInterruptible MessageSendResult(SendState.REJECTED)
                }
                val request = if (forwardFrom == null)
                    ChatSend.requestBody(chatId, text, cid, attachments, replyId, marks, delivery)
                else ChatMessageActions.forwardBody(chatId, forwardFrom.first, forwardFrom.second, cid)
                if (!onDispatchAttempt()) return@runInterruptible MessageSendResult(SendState.REJECTED)
                submitted = true
                val pending = active.request(ChatSend.OPCODE, request, 10000)

                val reply = try {
                    pending.get(
                        11,
                        TimeUnit.SECONDS
                    )
                } catch (error: Exception) {
                    pending.cancel(false)

                    if (error is InterruptedException) {
                        Thread.currentThread().interrupt()
                    }

                    throw error
                }

                val result = ChatSend.result(
                    reply,
                    chatId,
                    cid
                )

                NetDiagnostics.write(
                    "CHAT_SEND $result"
                )

                val message =
                    if (result == SendState.ACCEPTED) {
                        parseSentMessage(
                            reply.body,
                            text
                        )
                    } else {
                        null
                    }

                NetDiagnostics.write(
                    "CHAT_SEND_MESSAGE parsed=${message != null}"
                )

                MessageSendResult(
                    state = result,
                    message = message,
                    clientId = cid
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            withContext(Dispatchers.IO) { reconnectOnTimeout(active, error) }
            if (!submitted) return@withLock MessageSendResult(SendState.REJECTED)
            NetDiagnostics.write(
                "CHAT_SEND UNCONFIRMED"
            )

            MessageSendResult(
                SendState.UNCONFIRMED, clientId = cid
            )
        }
    }

    private val previewMutations = mutableMapOf<Pair<String, String>, ConversationMessage>()

    fun updateActionPreview(event: ConversationEvent) {
        synchronized(unreadStateLock) {
            val key = event.chatId to event.message.id
            val before = previewMutations[key]
            val message = ConversationMerge.reconcile(before, event.message)
            if (message === before) return
            previewMutations[key] = message
            stateFlow.update { snapshot ->
                snapshot.copy(chats = snapshot.chats.map { chat ->
                    if (chat.id != event.chatId || chat.lastMessageId != message.id) chat
                    else chat.copy(preview = if (message.removed) null else message.quoteText())
                })
            }
        }
    }

    fun updateConfirmedPreview(chatId: String, message: ConversationMessage) {
        synchronized(unreadStateLock) {
            stateFlow.update { snapshot ->
                snapshot.copy(chats = snapshot.chats.map { chat ->
                    if (chat.id != chatId || (chat.messageTime ?: Long.MIN_VALUE) >
                        (message.time ?: Long.MIN_VALUE)) chat
                    else chat.copy(
                        preview = message.quoteText(), lastMessageId = message.id,
                        messageTime = message.time, time = formatChatTime(message.time)
                    )
                })
            }
        }
    }

    suspend fun forwardMessages(source: Chat, destination: Chat, messages: List<ConversationMessage>,
                                dispatchAllowed: (String) -> Boolean,
                                onDispatchAttempt: () -> Boolean,
                                onConfirmed: (ConversationMessage) -> Unit): Pair<Int, SendState> {
        val active = network ?: return 0 to SendState.REJECTED
        val from = source.id.toBigIntegerOrNull() ?: return 0 to SendState.REJECTED
        var count = 0
        var needsHistory = false
        for (message in messages) {
            val id = message.id.toBigIntegerOrNull() ?: return count to SendState.REJECTED
            val result = sendText(destination, "", expectedNetwork = active, forwardFrom = from to id,
                dispatchAllowed = { dispatchAllowed(message.id) },
                onDispatchAttempt = { dispatchAllowed(message.id) && onDispatchAttempt() })
            if (result.state != SendState.ACCEPTED) return count to result.state
            count++
            if (result.message == null) needsHistory = true else onConfirmed(result.message)
        }
        if (needsHistory && network === active) {
            try {
                loadHistory(destination).filterNot { it.removed }.forEach(onConfirmed)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A confirmed send must not be retried when history refresh fails.
            }
        }
        return count to SendState.ACCEPTED
    }

    fun changePin(chatId: String, pin: MessagePin?) = synchronized(unreadStateLock) {
        stateFlow.update { s -> s.copy(chats = s.chats.map { if (it.id == chatId) it.copy(pinnedMessage = pin) else it }) }
    }

    fun hasObservedRemoval(chatId: String, messageId: String): Boolean = synchronized(unreadStateLock) {
        previewMutations[chatId to messageId]?.removed == true
    }

    fun observedEditMutation(chatId: String, messageId: String): ConversationMessage? = synchronized(unreadStateLock) {
        previewMutations[chatId to messageId]
    }

    fun changePinIfCurrent(
        chatId: String,
        expectedPin: MessagePin?,
        expectedEpoch: Long,
        expectedAccount: String?,
        pin: MessagePin?
    ): Boolean = synchronized(unreadStateLock) {
        while (true) {
            val current = stateFlow.value
            val chat = current.chats.singleOrNull { it.id == chatId }
            if (chat == null || chat.pinnedMessage != expectedPin ||
                (pin != null && previewMutations[chatId to pin.id]?.removed == true) ||
                current.connection != Connection.Ready || !current.hasSnapshot ||
                current.sessionEpoch != expectedEpoch || current.localAccountId != expectedAccount
            ) return@synchronized false

            val updated = current.copy(chats = current.chats.map {
                if (it.id == chatId) it.copy(pinnedMessage = pin) else it
            })
            if (stateFlow.compareAndSet(current, updated)) return@synchronized true
        }
        @Suppress("UNREACHABLE_CODE")
        false
    }

    suspend fun readChatFeature(opcode: Int, body: Value.Object): Value.Object {
        require(opcode in setOf(MessageFeatures.SYNC, MessageFeatures.SECTION, MessageFeatures.ASSETS, MessageFeatures.DETAILS,
            MessageFeatures.GET_REACTIONS,
            ChatTools.POLLS, ChatTools.SEARCH, ChatTools.CONTACTS, ChatTools.HISTORY, 71, ChatMedia.VIDEO_PLAY, ChatMedia.AUDIO_PLAY))
        val active = checkNotNull(network)
        check(stateFlow.value.connection == Connection.Ready && active.state == ConnectionState.OPEN)
        return runInterruptible(Dispatchers.IO) {
            val pending = active.request(opcode, body, 10000)
            try {
                val reply = pending.get(11, TimeUnit.SECONDS)
                check(network === active && ChatMessageActions.result(reply, opcode) == SendState.ACCEPTED)
                reply.body as Value.Object
            } finally {
                if (!pending.isDone) pending.cancel(false)
            }
        }
    }

    suspend fun mutateMessage(chat: Chat, opcode: Int, body: Value.Object): Pair<SendState, Value?> =
        mutateMessageGuarded(chat, opcode, body) { true }

    suspend fun mutateMessageGuarded(
        chat: Chat, opcode: Int, body: Value.Object, onDispatch: () -> Unit = {}, dispatchAllowed: () -> Boolean
    ): Pair<SendState, Value?> = sendLock.withLock {
            val active = network
            if (active == null || stateFlow.value.connection != Connection.Ready ||
                !chat.canWriteMessages() || active.state != ConnectionState.OPEN || !dispatchAllowed()
            ) return@withLock SendState.REJECTED to null
            try {
                runInterruptible(Dispatchers.IO) {
                    if (!dispatchAllowed() || network !== active || active.state != ConnectionState.OPEN)
                        return@runInterruptible SendState.REJECTED to null
                    onDispatch()
                    val pending = active.request(opcode, body, 10000)
                    try {
                        val reply = pending.get(11, TimeUnit.SECONDS)
                        ChatMessageActions.result(reply, opcode) to reply.body
                    } catch (error: Exception) {
                        pending.cancel(false)
                        reconnectOnTimeout(active, error)
                        throw error
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                SendState.UNCONFIRMED to null
            }
        }

    private fun parseSentMessage(
        body: Value,
        submittedText: String
    ): ConversationMessage? {

        val root =
            (body as? Value.Object)?.fields
                ?: return null

        val fields =
            if (root.containsKey("message")) {
                (root["message"] as? Value.Object)
                    ?.fields ?: return null
            } else {
                root
            }

        val id = fields["id"]
            .chatNumericId()
            ?.takeIf { it.signum() > 0 }
            ?: return null

        val timestamp =
            (fields["time"] as? Value.Integer)
                ?.value
                ?.takeIf {
                    it.signum() > 0 &&
                    it.bitLength() <= 63
                }
                ?.toLong()
                ?: return null

        val sender = fields["sender"]
            .chatNumericId()

        val me = ownUserId

        if (
            sender != null &&
            me != null &&
            sender != me
        ) return null

        val removed =
            (fields["status"] as? Value.Text)
                ?.value == "REMOVED"

        val content = MessageContentParser.parse(
            fields = fields,
            source = "SENT",
            fallbackText = submittedText
        )

        return ConversationMessage(
            id = id.toString(),
            senderId = (sender ?: me)?.toString(),
            time = timestamp,
            text = content.text,
            outgoing = true,
            removed = removed,
            hasAttachments =
                content.hasAttachments,
            attachments =
                content.attachments,
            link = content.link,
            extras = MessageFeatures.parse(fields),
            edited = (fields["status"] as? Value.Text)?.value == "EDITED",
            revision = fields["updateTime"].chatNumericId()
                ?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }?.toLong()
        )
    }

    private fun reconnectOnTimeout(active: Network, error: Throwable) {
        if (network === active && isRequestTimeout(error)) active.close()
    }

    suspend fun loadHistory(
        chat: Chat,
        from: Long = maxOf(
            System.currentTimeMillis(),
            chat.messageTime
                ?.takeIf {
                    it > 0 && it < Long.MAX_VALUE
                }
                ?.plus(1L) ?: 0L
        ),
        knownIds: List<String> = emptyList()
    ): List<ConversationMessage> =
        runInterruptible(Dispatchers.IO) {
            val active = checkNotNull(network)

            check(stateFlow.value.connection == Connection.Ready)
            check(active.state == ConnectionState.OPEN)

            val chatId = chat.id.toBigInteger()
            val me = ownUserId

            val summary = ChatSummary(
                id = chatId,
                title = chat.title,
                kind = ChatKind.UNKNOWN,
                unread = null,
                lastEventTime = null
            )

            val opcode = if (knownIds.isEmpty()) ChatHistory.OPCODE else 71
            val request = if (knownIds.isEmpty()) ChatHistory.requestBody(summary, from)
                else LocalContract.fields(
                    "chatId" to Value.Integer(chatId),
                    "messageIds" to Value.Array(knownIds.map { Value.Integer(it.toBigInteger()) })
                )
            val pending = active.request(opcode, request, 10000)
            val reply = try {
                pending.get(11, TimeUnit.SECONDS)
            } catch (error: Exception) {
                pending.cancel(false)
                if (network === active && isRequestTimeout(error)) active.close()
                throw error
            }

            val body = reply.body as? Value.Object

            check(
                reply.command == 1 &&
                reply.opcode == opcode &&
                body != null &&
                !body.fields.containsKey("error")
            )

            val history = ChatHistory.parse(body, chatId)

            check(history.state == HistoryState.PRESENT)

            check(network === active)
            check(active.state == ConnectionState.OPEN)

            if ("contacts" in body.fields) catalog.people.seed(body)
            history.messages.map { message ->
                ConversationMessage(
                    id = message.id.toString(),
                    senderId = message.sender?.toString(),
                    time = message.time,
                    text = message.text,
                    outgoing = me != null && message.sender == me,
                    removed = message.removed,
                    hasAttachments = message.hasAttachments,
                    attachments = message.attachments,
                    link = message.link,
                    edited = message.edited,
                    revision = message.revision,
                    extras = message.extras,
                    clientId = message.clientId
                )
            }
        }

    fun resendCode() {
        val prompt = waiting.get() ?: return
        synchronized(prompt) {
            val due = prompt.resendAt ?: return
            if (android.os.SystemClock.elapsedRealtime() < due || !waiting.compareAndSet(prompt, null)) return
            prompt.challenge!!.requestResend()
            prompt.values.offer(CharArray(0))
        }
    }

    fun submit(form: AuthForm, input: String) {
        val prompt = waiting.get() ?: return
        synchronized(prompt) {
            if (prompt.form != form || !waiting.compareAndSet(prompt, null)) return
            val chars = input.toCharArray()
            if (!prompt.values.offer(chars)) chars.fill('\u0000')
        }
    }

    fun markOffline() {
        connectionState(Connection.Offline)
    }

    private fun connectionState(
        connection: Connection,
        error: String? = null,
        resetAvailable: Boolean = stateFlow.value.resetAvailable,
        retryable: Boolean = false
    ) {
        stateFlow.update { it.copy(connection = connection, form = null, error = error,
            resetAvailable = resetAvailable, retryable = retryable) }
    }

    suspend fun run(retry: Boolean = false): ConnectionAttempt = owner.withLock {
        var resetAvailable = stateFlow.value.resetAvailable
        var readySince: Long? = null
        var authStage: String? = null
        connectionState(if (retry || stateFlow.value.hasSnapshot) Connection.Reconnecting else Connection.Connecting)
        try {
            runInterruptible(Dispatchers.IO) {
                val store = vault()
                val saved = store.load()
                resetAvailable = saved != null
                if (saved == null) {
                    var serverCode: String? = null
                var smsExplanation: String? = null
                    var releaseChecked = false
                    val flow = PhoneAuthorization { request ->
                        if (!releaseChecked) {
                            checkRelease(false)
                            releaseChecked = true
                        }
                        val active = network ?: open(Connection.Connecting)
                        val stage = when (request.opcode) {
                            17 -> "AUTH PHONE"
                            18 -> "AUTH SMS"
                            115 -> "AUTH 2FA"
                            else -> "AUTH"
                        }
                        authStage = stage
                    NetDiagnostics.write("$stage START")
                        val reply = active.request(request.opcode, request.body, 10000).get(11, TimeUnit.SECONDS)
                        serverCode = NetDiagnostics.reply(stage, reply)
                    smsExplanation = smsRejectionExplanation(reply)
                        reply
                    }
                    val result = flow.loginInteractive(readCode = { read(AuthForm.Code, it) }, read = { kind ->
                        val form = when (kind) {
                            PhoneInput.NUMBER -> AuthForm.Phone
                            PhoneInput.CODE -> AuthForm.Code
                            PhoneInput.PASSWORD -> AuthForm.Password
                        }
                        read(form)
                    })
                    NetDiagnostics.write("AUTH RESULT $result")
                    if (result != PhoneResult.AUTHORIZED) {
                        if (serverCode == "client.unsupported-version") checkRelease(true)
                        stateFlow.value = ChatScreen(Connection.Offline, error = smsExplanation ?: authorizationError(result, serverCode))
                        return@runInterruptible
                    }
                    authStage = null
                    val token = checkNotNull(flow.sessionToken).encodeToByteArray()
                    try { store.save(token) } finally { token.fill(0) }
                    resetAvailable = true
                    restore(store, checkNotNull(network), checkNotNull(flow.sessionToken), flow.passwordVerified)
                } else {
                    try {
                        val active = open(if (retry) Connection.Reconnecting else Connection.Restoring)
                        restore(store, active, saved.decodeToString())
                    } finally {
                        saved.fill(0)
                    }
                }
            }
            val active = network
            if (active != null && stateFlow.value.connection == Connection.Ready) {
                readySince = android.os.SystemClock.elapsedRealtime()
                val stopped = CompletableDeferred<Unit>()
                active.onTermination { stopped.complete(Unit) }
                coroutineScope {
                    val heartbeat = launch(Dispatchers.IO) {
                        while (isActive) {
                            delay(30_000)
                            val ok = runInterruptible {
                                val reply = active.request(1, LocalContract.fields("interactive" to Value.Bool(true)), 10000)
                                    .get(11, TimeUnit.SECONDS)
                                reply.command == 1 && (reply.body as? Value.Object)?.fields?.containsKey("error") != true
                            }
                            if (!ok) {
                                active.close()
                                return@launch
                            }
                        }
                    }
                    val events = launch(Dispatchers.IO) {
                        val updater = ChatListEvents(ownUserId)

                        while (isActive) {
                            while (isActive) {
                                val packet = active.pollEvent() ?: break

                                uploadReady(active, packet)

                                ReadEvents.parse(
                                    packet,
                                    ownUserId,
                                    diagnostics = {
                                        NetDiagnostics.write(it)
                                    }
                                )?.let { event ->
                                    applyReadEvent(event)
                                }


                                MessageFeatures.event(packet)?.let { reactionFlow.emit(it) }
                                val changes = ConversationEvents.changes(packet, ownUserId)
                                changes.forEach { event ->
                                    if (event.message.removed || (event.message.edited && !event.message.preservesText)) updateActionPreview(event)
                                    conversationEventsFlow.emit(event)
                                }

                                synchronized(unreadStateLock) {
                                    val current = stateFlow.value

                                    if (
                                        current.connection ==
                                            Connection.Ready &&
                                        changes.none { previewMutations[it.chatId to it.message.id]?.removed == true }
                                    ) {
                                        val updated = updater.apply(
                                            current.chats,
                                            packet,
                                            ::formatChatTime
                                        )

                                        if (
                                            updated !== current.chats
                                        ) {
                                            val previous =
                                                current.chats.associateBy {
                                                    it.id
                                                }

                                            updated.forEach { chat ->
                                                val before =
                                                    previous[chat.id]

                                                if (
                                                    before?.lastMessageId !=
                                                        chat.lastMessageId ||
                                                    before?.unread !=
                                                        chat.unread
                                                ) {
                                                    unreadRevisions[chat.id] =
                                                        unreadRevision(
                                                            chat.id
                                                        ) + 1L
                                                }
                                            }

                                            stateFlow.update { latest ->
                                                if (
                                                    latest.connection ==
                                                        Connection.Ready
                                                ) {
                                                    latest.copy(
                                                        chats = updated
                                                    )
                                                } else {
                                                    latest
                                                }
                                            }

                                            NetDiagnostics.write(
                                                "CHAT_LIVE UPDATED"
                                            )
                                        }
                                    }
                                }
                            }

                            delay(100)
                        }
                    }
                    try { stopped.await() } finally {
                        heartbeat.cancel()
                        events.cancel()
                    }
                }
                connectionState(Connection.Reconnecting, "Соединение прервано.", true, retryable = true)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val failure = networkFailure(error)
            val code = NetDiagnostics.safeCode(failure?.sessionReply?.terminalCode ?: failure?.sessionReply?.code?.name)
            if (code == "client.unsupported-version") {
                runInterruptible(Dispatchers.IO) { checkRelease(true) }
            }
            val problem = failure?.problem ?: network?.failure
            NetDiagnostics.write("FAILURE category=${problem ?: error.javaClass.simpleName}" +
                (code?.let { " code=$it" } ?: ""))
            val transient = problem in setOf(NetworkProblem.DNS, NetworkProblem.TCP, NetworkProblem.TRANSPORT,
                NetworkProblem.WEBSOCKET, NetworkProblem.CLOSED, NetworkProblem.TIMEOUT) || isRequestTimeout(error)
            val recoverable = resetAvailable && transient
            connectionState(if (recoverable) Connection.Reconnecting else Connection.Failed,
                when (authStage) {
                    "AUTH SMS" -> "Связь прервалась на этапе подтверждения кода. " + connectionError(error, problem)
                    "AUTH 2FA" -> "Не удалось завершить проверку пароля. " + connectionError(error, problem)
                    else -> connectionError(error, problem)
                }, resetAvailable || error is SessionStorageException, retryable = recoverable)
        } catch (_: LinkageError) {
            connectionState(Connection.Failed, "Сетевой модуль недоступен.", resetAvailable)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { network?.close() }
                network = null
            }
        }
        if (!stateFlow.value.retryable) ConnectionAttempt.Stop
        else if (readySince?.let { android.os.SystemClock.elapsedRealtime() - it >= 30_000 } == true)
            ConnectionAttempt.RetryAfterReady
        else ConnectionAttempt.Retry
    }

    suspend fun clear(): Boolean = owner.withLock {
        try {
            withContext(Dispatchers.IO) { vault().clear() }
            synchronized(unreadStateLock) { previewMutations.clear() }
            stateFlow.value = ChatScreen()
            true
        } catch (_: Exception) {
            stateFlow.value = ChatScreen(Connection.Offline, error = "Не удалось удалить локальную сессию.", resetAvailable = true)
            false
        }
    }

    private fun open(connection: Connection): Network {
        connectionState(connection)
        val active = createNetwork()
        network = active
        try {
            active.start()
        } catch (error: NetworkFailure) {
            val code = NetDiagnostics.safeCode(error.sessionReply?.terminalCode ?: error.sessionReply?.code?.name)
            NetDiagnostics.write("SESSION_INIT FAILED category=${error.problem}" + (code?.let { " code=$it" } ?: ""))
            throw error
        }
        return active
    }

    private fun read(form: AuthForm, challenge: CodeChallenge? = null): CharArray? {
        val prompt = Prompt(form, challenge)
        waiting.set(prompt)
        stateFlow.value = ChatScreen(if (network == null) Connection.Offline else Connection.Authorizing, form = form, resendAt = prompt.resendAt)
        var accepted: CharArray? = null
        try {
            // MAX can duplicate an in-app code by SMS after five minutes.
            val waitMillis = if (challenge == null) 180_000L else
                maxOf(600_000L, if (challenge.canResend) challenge.delayMillis + 180_000L else 0L)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis)
            while (System.nanoTime() < deadline) {
                val active = network
                if (active != null && active.state != ConnectionState.OPEN) {
                    throw NetworkFailure(active.failure ?: NetworkProblem.CLOSED)
                }
                accepted = prompt.values.poll(250, TimeUnit.MILLISECONDS)
                if (accepted != null) return accepted
            }
            return null
        } finally {
            synchronized(prompt) {
                waiting.compareAndSet(prompt, null)
                prompt.values.poll()?.fill('\u0000')
            }
            if (accepted != null) stateFlow.value = ChatScreen(Connection.Connecting)
        }
    }

    private fun restore(store: SessionVault, active: Network, token: String, usedPassword: Boolean = false) {
        connectionState(if (stateFlow.value.hasSnapshot) Connection.Reconnecting else Connection.Restoring, resetAvailable = true)
        NetDiagnostics.write("LOGIN START")
        var code: String? = null
        val login = loginSession(active, token) { code = NetDiagnostics.reply("LOGIN", it) }
        if (login == null) {
            NetDiagnostics.write("LOGIN RESULT REJECTED")
            if (code == "client.unsupported-version") checkRelease(true)
            val invalid = invalidSavedSession(code)
            connectionState(if (invalid) Connection.AuthorizationRequired else Connection.Failed,
                "Сервер отклонил сохранённую сессию.", resetAvailable = true)
            return
        }
        NetDiagnostics.write("LOGIN RESULT OK renewed=${login.replacement != null}")
        login.replacement?.encodeToByteArray()?.let { replacement ->
            try { store.save(replacement) } finally { replacement.fill(0) }
        }
        if (!stateFlow.value.hasSnapshot) connectionState(Connection.Syncing, resetAvailable = true)
        catalog.people.clear()
        catalog.people.seed(login.body)
        val profile = login.body.fields["profile"] as? Value.Object
        val contact = profile?.fields?.get("contact") as? Value.Object

        ownUserId = contact?.fields?.get("id").chatNumericId()

        val snapshot = ChatSync.complete(active, login.body, NetDiagnostics::write)
        if (snapshot.state != ChatFieldState.PRESENT) {
            connectionState(Connection.Failed, "Не удалось загрузить список чатов.", resetAvailable = true, retryable = true)
            return
        }
        val chats = snapshot.chats.sortedWith(
            compareByDescending<ChatSummary> {
                it.lastMessageTime?.toBigInteger() ?: it.lastEventTime
            }
        ).map {
            Chat(
                id = it.id.toString(),
                title = if (it.isSelf) "Избранное"
                    else it.title?.let(ChatList::safeTitle) ?: "Чат",
                time = formatChatTime(it.lastMessageTime
                    ?: it.lastEventTime
                        ?.takeIf { value -> value.bitLength() <= 63 }
                        ?.toLong()),
                unread = it.unread
                    ?.takeIf { count -> count.bitLength() <= 31 }
                    ?.toInt(),
                preview = it.lastMessagePreview,
                avatarUrl = it.avatarUrl,
                isSelf = it.isSelf,
                messageTime = it.lastMessageTime
                    ?: it.lastEventTime
                        ?.takeIf { value -> value.bitLength() <= 63 }
                        ?.toLong(),
                lastMessageId = it.lastMessageId?.toString(),
                members = it.members, pinnedMessage = it.pinnedMessage,
                kind = it.kind
            )
        }

        NetDiagnostics.write(
            "CHAT_PREVIEWS known=${chats.count { it.preview != null }} total=${chats.size}"
        )
        NetDiagnostics.write(
            "CHAT_TIMES known=${chats.count { it.time.isNotBlank() }} total=${chats.size}"
        )
        NetDiagnostics.write(
            "CHAT_AVATARS known=${chats.count { it.avatarUrl != null }} total=${chats.size}"
        )
        check(active.state == ConnectionState.OPEN) { "Connection lost during synchronization" }
        synchronized(unreadStateLock) {
            unreadRevisions.clear()
            observedReadMarks.clear()

            stateFlow.value = ChatScreen(
                Connection.Ready,
                chats,
                resetAvailable = true, hasSnapshot = true, sessionEpoch = stateFlow.value.sessionEpoch + 1,
                localAccountId = ownUserId?.toString(),
                passwordEnabled = usedPassword || hasMaxPassword(profile, contact)
            )
        }
    }
}

internal class ChatsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = testRepository ?: run {
        val versionProvider = AndroidVersionProvider(application)
        ChatRepository(
            checkRelease = { force -> versionProvider.check(force) },
            vault = { AndroidSessionStore(application) },
            createNetwork = {
                val profile = installationProfile(application)
                NetDiagnostics.write("CLIENT profile=${profile.mobileClientType} appVersion=${MicaApplication.VERSION} buildNumber=${MicaApplication.BUILD}")
                KolibriTransport.network(true, profile, report = NetDiagnostics::write)
            }
        )
    }
    val state = repository.state
    fun passwordSetup(screen: ChatScreen) = repository.passwordSetup(screen)

    init {
        PrivacySettings.initialize(application)
    }

    val ghostMode = PrivacySettings.ghostMode
    private val deletedViewPreferences = application.getSharedPreferences("mica-chat-display", Context.MODE_PRIVATE)
    private val showDeletedMessagesFlow = MutableStateFlow(
        deletedViewPreferences.getBoolean("show_deleted_messages", true)
    )
    val showDeletedMessages = showDeletedMessagesFlow.asStateFlow()
    private val deletedPreviews = DeletedMessagePreview(initiallyEnabled = showDeletedMessagesFlow.value)
    private val deletedArchive = DeletedArchiveController(
        java.io.File(application.noBackupFilesDir, DELETED_ARCHIVE_DIRECTORY),
        java.io.File(application.cacheDir, "mica-attachments"),
        viewModelScope
    )
    val deletedMessagePreviews = deletedArchive.snapshot
    private var deletedArchiveResetting = false
    @Volatile private var deleteAccountLifetime = 0L
    private val localDeletesInFlight = ConcurrentHashMap.newKeySet<ConfirmedConversationDelete>()

    init {
        if (!showDeletedMessagesFlow.value) deletedArchive.selectOwner(null, purge = true)
    }

    private fun archiveOwner(screen: ChatScreen = state.value): String? =
        screen.localAccountId?.takeIf {
            !deletedArchiveResetting && showDeletedMessagesFlow.value && screen.hasSnapshot && screen.connection != Connection.AuthorizationRequired
        }

    fun setShowDeletedMessages(enabled: Boolean): Boolean {
        if (!deletedViewPreferences.edit().putBoolean("show_deleted_messages", enabled).commit()) return false
        deletedPreviews.setEnabled(enabled)
        showDeletedMessagesFlow.value = enabled
        deletedArchive.selectOwner(archiveOwner(), purge = !enabled)
        enableArchiveMediaRetention(archiveOwner() != null)
        return true
    }

    internal suspend fun archivedAttachment(
        chatId: String, messageId: String, attachment: ArchivedDeletedAttachment
    ): AttachmentFileLoader.DownloadedFile? {
        val owner = archiveOwner() ?: return null
        if (deletedArchive.snapshot.value.owner != owner || conversationFlow.value?.chat?.id != chatId) return null
        val file = withContext(Dispatchers.IO) { deletedArchive.fileFor(chatId, messageId, attachment) } ?: return null
        if (archiveOwner() != owner || conversationFlow.value?.chat?.id != chatId) return null
        return AttachmentFileLoader.DownloadedFile(file, attachment.name, attachment.size)
    }

    private fun enableArchiveMediaRetention(enabled: Boolean) {
        AttachmentImageLoader.setOriginalRetentionEnabled(enabled)
        CompletedPlaybackOriginals.setEnabled(enabled)
    }

    private fun captureDeletedPreview(
        chatId: String,
        messageId: String,
        previous: ConversationMessage?,
        locallyDeleted: Boolean = false,
        confirmedTime: Long? = null
    ): Boolean {
        if (locallyDeleted || localDeletesInFlight.any {
                it.scope.chatId == chatId && messageId in it && it.scope.accountLifetime == deleteAccountLifetime
            }) {
            deletedPreviews.discard(chatId, messageId)
            deletedArchive.discard(chatId, messageId)
            return false
        }
        if (deletedPreviews.isTerminal(chatId, messageId)) return false
        val own = archiveOwner()
        val original = previous?.takeIf { !it.removed && !it.partial && !it.outgoing &&
            it.senderId != null && it.senderId != own }
        if (original != null) deletedPreviews.observeLive(chatId, messageId, true, original.text)
        val text = deletedPreviews.observeRemoval(chatId, messageId)
        if (own == null) return false
        deletedArchive.selectOwner(own)
        val sources = original?.attachments.orEmpty().mapNotNull { item ->
            when (item) {
                is ChatAttachment.File -> {
                    val transfer = fileTransfers.value[FileTransferKey(chatId, messageId, item.id.toString())]
                    val local = transfer?.downloadedFile?.takeIf { transfer.state == FileTransferState.Downloaded &&
                        (item.size == null || item.size == it.size) && DeletedAttachmentFiles.eligibleSize(it.size) }
                    local?.let { DeletedArchiveController.Source(item.id.toString(), it.displayName, "file", it.size, it.file) }
                }
                is ChatAttachment.Photo -> {
                    val bytes = item.baseUrl?.let(AttachmentImageLoader::completedOriginal)
                    bytes?.let { DeletedArchiveController.Source(item.id.toString(),
                        archivedMediaName(it, "photo"), "photo", it.size.toLong(), bytes = it) }
                }
                is ChatAttachment.Audio, is ChatAttachment.Video -> {
                    val audio = item as? ChatAttachment.Audio
                    val kind = if (audio != null) "audio" else "video"
                    val id = audio?.id ?: (item as ChatAttachment.Video).id
                    val bytes = CompletedPlaybackOriginals.get(chatId, item.mediaKey(messageId))
                    bytes?.let { DeletedArchiveController.Source(id.toString(),
                        archivedMediaName(it, kind), kind, it.size.toLong(), bytes = it) }
                }
                else -> null
            }
        }
        if (text == null && sources.isEmpty()) return false
        deletedArchive.record(ArchivedDeletedMessage(chatId, messageId, text, original?.time ?: confirmedTime), sources)
        return true
    }

    fun setGhostMode(enabled: Boolean): Boolean {
        val saved = PrivacySettings.setGhostMode(
            getApplication<Application>(),
            enabled
        )

        if (saved) {
            cancelPendingRead()

            NetDiagnostics.write(
                "GHOST_MODE enabled=$enabled"
            )
        }

        return saved
    }
    private var work: Job? = null
    private var backgroundPause: Job? = null
    private val supervisor = ReconnectSupervisor()
    private val routes = if (testRepository != null) kotlinx.coroutines.flow.flowOf(RouteState(true))
        else defaultRoutes(application)
    private val standalonePending = mutableSetOf<String>()
    private val unconfirmedClientIds = mutableMapOf<String, Long>()
    private var observedEpoch = 0L

    private val conversationFlow =
        MutableStateFlow<ConversationState?>(null)

    val conversation = conversationFlow.asStateFlow()
    internal val deliveryConversationInstance: Long get() = conversationGeneration
    private val pollSubmissionsFlow = MutableStateFlow<Map<String, PollSubmission>>(emptyMap())
    val pollSubmissions = pollSubmissionsFlow.asStateFlow()
    private val pollDraftsFlow = MutableStateFlow(ConversationPollDraftStore())
    val pollDrafts = pollDraftsFlow.asStateFlow()
    private var pollDraftAccountLifetime = 0L

    fun pollDraftTarget(chatId: String): ConversationPollDraftTarget? {
        val owner = pollDraftsFlow.value.account ?: return null
        if (!isCurrentPollDraftAccount(owner) || conversationFlow.value?.chat?.id != chatId) return null
        return ConversationPollDraftTarget(owner, chatId, conversationGeneration)
    }

    fun updatePollDraft(target: ConversationPollDraftTarget, change: (PollDraft) -> PollDraft): PollDraft? {
        val next = pollDraftsFlow.value.update(
            target, pollDraftTarget(target.chatId), currentPollSubmission(target.chatId), change
        ) ?: return null
        pollDraftsFlow.value = next
        return next.draftFor(target) ?: PollDraft()
    }

    fun discardPollDraft(target: ConversationPollDraftTarget): Boolean {
        val next = pollDraftsFlow.value.discard(
            target, pollDraftTarget(target.chatId), currentPollSubmission(target.chatId)
        ) ?: return false
        pollDraftsFlow.value = next
        return true
    }

    private fun currentPollSubmission(chatId: String) =
        pollSubmissionsFlow.value[chatId] ?: PollSubmission.Editing

    private fun selectPollDraftAccount(accountId: String?) {
        if (pollDraftsFlow.value.account?.id == accountId) return
        val owner = accountId?.let { ConversationPollDraftAccount(it, ++pollDraftAccountLifetime) }
        pollDraftsFlow.value = ConversationPollDraftStore(owner)
        pollSubmissionsFlow.value = emptyMap()
    }

    private fun isCurrentPollDraftAccount(account: ConversationPollDraftAccount?): Boolean {
        val screen = state.value
        return account != null && pollDraftsFlow.value.account == account && screen.hasSnapshot &&
            screen.localAccountId == account.id && screen.connection != Connection.AuthorizationRequired
    }

    private fun clearAcceptedPollDraft(account: ConversationPollDraftAccount?, chatId: String) {
        if (account == null || !isCurrentPollDraftAccount(account)) return
        pollDraftsFlow.update { it.accepted(account, chatId) }
    }

    private fun updatePollSubmission(chatId: String, update: (PollSubmission) -> PollSubmission) {
        pollSubmissionsFlow.update { states ->
            val next = update(states[chatId] ?: PollSubmission.Editing)
            if (next == PollSubmission.Editing) states - chatId else states + (chatId to next)
        }
    }

    fun clearPollSubmission(chatId: String) = updatePollSubmission(chatId) {
        if (it.canSubmit || it.closesEditor) PollSubmission.Editing else it
    }

    private val previews = RecentHistory()
    private var historyWork: Job? = null
    @Volatile private var conversationGeneration = 0L

    private var readReceiptWork: Job? = null

    private val confirmedReadMessages =
        mutableMapOf<String, ConversationMessage>()

    private var pendingReadMessage:
        ConversationMessage? = null

    private fun compareReadPosition(
        first: ConversationMessage,
        second: ConversationMessage
    ): Int {
        val timeComparison =
            (first.time ?: Long.MIN_VALUE)
                .compareTo(second.time ?: Long.MIN_VALUE)

        if (timeComparison != 0) {
            return timeComparison
        }

        return first.id.toBigInteger()
            .compareTo(second.id.toBigInteger())
    }

    private fun cancelPendingRead() {
        readReceiptWork?.cancel()
        readReceiptWork = null
        pendingReadMessage = null
    }

    fun onMessageViewed(
        chatId: String,
        messageId: String
    ) {
        if (!PrivacySettings.allowsReadReceipts()) {
            return
        }

        val opened = conversationFlow.value ?: return

        if (
            opened.chat.id != chatId ||
            opened.status != ConversationStatus.Ready ||
            opened.chat.isSelf ||
            state.value.connection != Connection.Ready
        ) return

        val message = opened.messages.firstOrNull {
            it.id == messageId
        } ?: return

        if (
            message.outgoing ||
            message.removed ||
            message.time == null ||
            message.senderId == null
        ) return

        val confirmed = confirmedReadMessages[chatId]

        if (
            confirmed != null &&
            compareReadPosition(message, confirmed) <= 0
        ) return

        val pending = pendingReadMessage

        if (
            pending != null &&
            compareReadPosition(message, pending) <= 0
        ) return

        readReceiptWork?.cancel()
        pendingReadMessage = message

        val generation = conversationGeneration
        val chat = opened.chat

        readReceiptWork = viewModelScope.launch {
            try {
                delay(400)

                if (
                    generation != conversationGeneration ||
                    conversationFlow.value?.chat?.id != chatId ||
                    !PrivacySettings.allowsReadReceipts()
                ) return@launch

                val result = repository.markMessageRead(
                    chat,
                    message
                )

                if (result != null) {
                    val previous =
                        confirmedReadMessages[chatId]

                    if (
                        previous == null ||
                        compareReadPosition(
                            message,
                            previous
                        ) > 0
                    ) {
                        confirmedReadMessages[chatId] =
                            message
                    }

                    NetDiagnostics.write(
                        "READ_VISIBLE ACCEPTED"
                    )
                }

            } finally {
                if (
                    generation == conversationGeneration &&
                    pendingReadMessage?.id == message.id
                ) {
                    pendingReadMessage = null
                }
            }
        }
    }


    val messageCatalog = repository.catalog
    private val draftMarks = mutableMapOf<String, List<TextMark>>()
    private val reactionUpdates = linkedMapOf<Pair<String, String>, ReactionSummary>()
    private val pendingReactionsFlow = MutableStateFlow<Set<ReactionActionKey>>(emptySet())
    val pendingReactions = pendingReactionsFlow.asStateFlow()
    @Volatile private var reactionResetGeneration = 0L

    fun reactionScope(screen: ChatScreen): ReactionActionScope? =
        if (screen.hasSnapshot && screen.connection != Connection.AuthorizationRequired) {
            ReactionActionScope(screen.localAccountId, screen.sessionEpoch, reactionResetGeneration)
        } else null

    private val drafts = mutableMapOf<String, String>()
    private val sendingChats = mutableSetOf<String>()

    private val unconfirmedDrafts =
        mutableMapOf<String, String>()

    private val pendingLiveMessages =
        linkedMapOf<String, ConversationMessage>()

    private val messageMutations = mutableMapOf<Pair<String, String>, ConversationMessage>()
    private val uncertainOperations = mutableSetOf<String>()
    private val busyMessageOperations = mutableSetOf<String>()

    private val recentConversationEvents =
        linkedMapOf<Pair<String, String>, ConversationMessage>()

    private fun rememberConversationEvent(
        event: ConversationEvent
    ) {

        val key = event.chatId to event.message.id

        val before = recentConversationEvents.remove(key)
        recentConversationEvents[key] = ConversationMerge.reconcile(before, event.message)
        if (event.message.edited || event.message.removed) {
            messageMutations[key] = ConversationMerge.reconcile(messageMutations[key], event.message)
        }

        while (recentConversationEvents.size > 256) {

            recentConversationEvents.remove(
                recentConversationEvents.keys.first()
            )
        }
    }

    private fun recentMessages(
        chatId: String
    ): List<ConversationMessage> =
        recentConversationEvents
            .filterKeys { it.first == chatId }
            .values
            .toList()

    init {
        viewModelScope.launch {
            repository.conversationEvents.collect { event ->
                applyConversationEvent(event)
            }
        }
    }

    init {
        viewModelScope.launch { repository.reactions.collect(::updateReaction) }
    }

    private val reactionReads = mutableSetOf<Job>()

    private fun cancelReactionReads() {
        reactionReads.toList().forEach { it.cancel() }
        reactionReads.clear()
    }

    private fun loadReactions(chat: Chat, messages: List<ConversationMessage>) {
        val ids = messages.asReversed().filterNot { it.removed || it.partial }.map { it.id }.distinct()
        if (ids.isEmpty()) return
        val generation = conversationGeneration
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                for (batch in ids.chunked(40)) {
                    val before = batch.associateWith { reactionUpdates[chat.id to it] }
                    val received = try { messageCatalog.reactionPage(chat, batch) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { return@launch }
                    ensureActive()
                    val state = conversationFlow.value ?: return@launch
                    if (generation != conversationGeneration || state.chat.id != chat.id) return@launch
                    if (received.isEmpty()) continue
                    var changed = false
                    val rows = state.messages.map { row ->
                        val summary = received[row.id]
                        // Keep notifications and taps that arrived while this page was in flight.
                        if (summary == null || row.removed || summary == row.extras.reactions ||
                            reactionUpdates[chat.id to row.id] !== before[row.id]) row
                        else {
                            changed = true
                            row.copy(extras = row.extras.copy(reactions = summary))
                        }
                    }
                    if (changed) conversationFlow.value = state.copy(messages = rows)
                }
            } finally { reactionReads.remove(coroutineContext.job) }
        }
        reactionReads.add(job)
        job.start()
    }

    private fun updateReaction(event: ReactionEvent) {
        val key = event.chat to event.id
        val opened = conversationFlow.value
        val old = opened?.takeIf { it.chat.id == event.chat }?.messages?.find { it.id == event.id }
        val previous = reactionUpdates[key] ?: old?.extras?.reactions
        val mine = if (event.hasMine) event.summary.mine else previous?.mine?.takeIf { it in event.summary.counts }
        val summary = event.summary.copy(mine = mine)
        reactionUpdates.remove(key)
        reactionUpdates[key] = summary
        if (reactionUpdates.size > 512) reactionUpdates.remove(reactionUpdates.keys.first())
        if (opened != null && old != null && !old.removed) {
            conversationFlow.value = opened.copy(messages = opened.messages.map {
                if (it.id == old.id) it.copy(extras = it.extras.copy(reactions = summary)) else it
            })
        }
    }

    fun pinMessage(intent: MessagePinIntent, notify: Boolean) {
        val startingState = state.value
        val chatId = intent.chatId.toBigIntegerOrNull() ?: return
        val choiceId = intent.targetId.toBigIntegerOrNull()?.takeIf { it.signum() > 0 } ?: return
        val expectedSession = startingState.sessionEpoch
        val accountId = startingState.localAccountId

        fun sameSession(screen: ChatScreen) =
            screen.hasSnapshot && screen.connection == Connection.Ready &&
                screen.localAccountId == accountId && screen.sessionEpoch == expectedSession

        fun resolveLatest(): Pair<Chat, MessagePinResolution<ConversationMessage>>? {
            val opened = conversationFlow.value ?: return null
            val screen = state.value
            if (opened.chat.id != intent.chatId || opened.status != ConversationStatus.Ready ||
                (intent.operation == MessagePinOperation.Pin && opened.loadingOlder) ||
                !sameSession(screen) || repository.hasObservedRemoval(intent.chatId, intent.targetId)
            ) return null
            val listed = screen.chats.singleOrNull { it.id == intent.chatId }?.takeIf { it.canWriteMessages() }
                ?: return null
            if (accountId != null && deletedArchive.snapshot.value.let { archive ->
                    archive.owner == accountId && archive.rows.any { it.chatId == intent.chatId && it.messageId == intent.targetId }
                }) return null
            val resolution = intent.resolve(listed.id, listed.pinnedMessage?.id, opened.messages,
                ConversationMessage::id, ConversationMessage::removed) ?: return null
            return listed to resolution
        }

        val (chat, resolved) = resolveLatest() ?: return
        val id = choiceId.takeIf { resolved is MessagePinResolution.Pin }
        val pinBeforeDispatch = chat.pinnedMessage
        operate("pin:${chat.id}") {
            val (result) = repository.mutateMessageGuarded(
                chat, ChatTools.PIN, ChatTools.pinRequest(chatId, id, id != null && notify)
            ) { resolveLatest() != null }
            if (result == SendState.ACCEPTED) {
                // A delete, edit, or newer pin can arrive while awaiting the acknowledgement.
                val (latestChat, latest) = resolveLatest() ?: return@operate result
                if (latestChat.pinnedMessage != pinBeforeDispatch) return@operate result
                val pin = when (latest) {
                    is MessagePinResolution.Pin -> MessagePin(latest.message.id, latest.message.quoteText())
                    MessagePinResolution.Unpin -> null
                }
                if (repository.changePinIfCurrent(chat.id, pinBeforeDispatch, expectedSession, accountId, pin)) {
                    conversationFlow.update { opened ->
                        if (opened?.chat?.id == chat.id && opened.chat.pinnedMessage == pinBeforeDispatch)
                            opened.copy(chat = opened.chat.copy(pinnedMessage = pin))
                        else opened
                    }
                }
            }
            result
        }
    }

    // True means admitted to the existing single in-flight action, not acknowledged.
    fun react(target: ReactionActionKey, conversationInstance: Long, emoji: String): Boolean {
        val screen = state.value
        val opened = conversationFlow.value ?: return false
        val chat = opened.chat
        if (reactionScope(screen) != target.scope || screen.connection != Connection.Ready ||
            conversationGeneration != conversationInstance || chat.id != target.chatId ||
            !chat.canWriteMessages() || opened.status != ConversationStatus.Ready) return false
        val current = opened.messages.find { it.id == target.messageId && !it.removed } ?: return false
        val id = current.id.toBigIntegerOrNull()?.takeIf { it.signum() > 0 } ?: return false
        val chatId = chat.id.toBigIntegerOrNull() ?: return false
        val next = emoji.takeUnless { it == current.extras.reactions.mine }
        val opcode = if (next == null) MessageFeatures.REMOVE else MessageFeatures.REACT
        val request = MessageFeatures.reactionBody(chatId, id, next)
        fun stillRelevant(requireReady: Boolean = false): Boolean {
            fun currentScope(): ReactionActionScope? {
                val latest = state.value
                return if (!requireReady || latest.connection == Connection.Ready) reactionScope(latest) else null
            }
            if (currentScope() != target.scope) return false
            val knownRemoved = repository.hasObservedRemoval(target.chatId, target.messageId) ||
                conversationFlow.value?.takeIf { it.chat.id == target.chatId }
                    ?.messages?.any { it.id == target.messageId && it.removed } == true
            // Read the latest scope again after the tombstone check, which can run on the I/O thread.
            return target.scope.allows(currentScope(), knownRemoved)
        }
        if (!stillRelevant(requireReady = true)) return false
        return operate(target.operationKey, canNotify = {
            conversationGeneration == conversationInstance && stillRelevant()
        }, onBusyChange = { busy ->
            pendingReactionsFlow.update { if (busy) it + target else it - target }
        }) {
            val dispatched = AtomicBoolean(false)
            val (result, body) = repository.mutateMessageGuarded(
                chat, opcode, request, onDispatch = { dispatched.set(true) },
                dispatchAllowed = { stillRelevant(requireReady = true) }
            )
            if (!dispatched.get() || !stillRelevant()) return@operate null
            if (result == SendState.ACCEPTED) {
                val info = (body as? Value.Object)?.fields?.get("reactionInfo") ?: body
                val previous = reactionUpdates[chat.id to current.id] ?: current.extras.reactions
                val summary = MessageFeatures.reactions(info)?.copy(mine = next) ?: previous.withMine(next)
                updateReaction(ReactionEvent(chat.id, current.id, summary, true))
            }
            result
        }
    }

    private fun applyConversationEvent(event: ConversationEvent, locallyDeleted: Boolean = false) {
        val key = event.chatId to event.message.id
        val previous = conversationFlow.value?.takeIf { it.chat.id == event.chatId }
            ?.messages?.firstOrNull { it.id == event.message.id }
            ?: recentConversationEvents[key]
            ?: if (event.message.removed) previews.get(event.chatId).firstOrNull { it.id == event.message.id } else null
        val remembered = if (event.message.removed) {
            val retained = captureDeletedPreview(event.chatId, event.message.id, previous, locallyDeleted, event.message.time)
            // The rolling conversation cache keeps only the ordinary tombstone, never its original text.
            if (retained && previous != null && !previous.removed && !previous.partial)
                event.copy(message = ConversationMerge.reconcile(previous, event.message)) else event
        } else {
            val row = ConversationMerge.reconcile(previous, event.message)
            if (!row.removed && !row.partial) {
                deletedPreviews.observeLive(event.chatId, row.id, !row.outgoing && row.senderId != null &&
                    row.senderId != state.value.localAccountId, row.text)
            }
            event
        }
        rememberConversationEvent(remembered)
        if (event.message.removed || event.message.edited && !event.message.preservesText) {
            val pin = state.value.chats.find { it.id == event.chatId }?.pinnedMessage
            if (pin?.id == event.message.id) {
                repository.changePin(event.chatId, if (event.message.removed) null else pin.copy(text = event.message.quoteText()))
            }
        }

        val beforeEvent = conversationFlow.value ?: return
        if (beforeEvent.chat.id != event.chatId) return
        val opened = if (event.message.removed) beforeEvent.closeRemovedEdit(event.chatId, event.message.id)
            .clearRemovedReply(ReplyTargetIntent(event.chatId, event.message.id)) else beforeEvent

        if (!event.message.edited && !event.message.removed &&
            opened.messages.any { it.id == event.message.id }) return

        if (
            opened.status == ConversationStatus.Loading ||
            opened.loadingOlder
        ) {
            // The history row may wait for the merge; an authoritative deletion closes its editor now.
            if (opened !== beforeEvent) conversationFlow.value = opened
            pendingLiveMessages[event.message.id] = ConversationMerge.reconcile(
                pendingLiveMessages[event.message.id], event.message
            )

            if (pendingLiveMessages.size > 256) {
                pendingLiveMessages.remove(
                    pendingLiveMessages.keys.first()
                )
            }

            return
        }

        if (opened.status != ConversationStatus.Ready) {
            if (opened !== beforeEvent) conversationFlow.value = opened
            return
        }

        val merged = mergeConversationMessages(
            opened.messages,
            listOf(event.message)
        )

        conversationFlow.value = opened.copy(
            messages = merged
        )

        NetDiagnostics.write(
            "CONVERSATION_LIVE INSERT"
        )
    }

    private fun mergeConversationMessages(
        current: List<ConversationMessage>,
        incoming: List<ConversationMessage>
    ): List<ConversationMessage> {
        val chatId = conversationFlow.value?.chat?.id
        val combined = ConversationMerge.merge(current, incoming)
        val oldRows = if (chatId != null && combined.any { it.removed || messageMutations[chatId to it.id]?.removed == true }) {
            current.associateBy { it.id }
        } else emptyMap()
        if (messageMutations.isEmpty() && reactionUpdates.isEmpty() && combined.none { it.removed }) {
            return combined
        }
        val mergedRows = combined.mapNotNull { message ->
            val mutation = chatId?.let { messageMutations[it to message.id] }
            val merged = if (mutation == null) message else ConversationMerge.reconcile(message, mutation)
            if (merged.removed && chatId != null) {
                captureDeletedPreview(chatId, merged.id, oldRows[merged.id], confirmedTime = merged.time)
            }
            if (merged.removed && merged.partial) return@mapNotNull null
            val reactions = chatId?.let { reactionUpdates[it to message.id] }
            if (reactions == null || merged.removed) merged else merged.copy(extras = merged.extras.copy(reactions = reactions))
        }
        return mergedRows
    }

    private fun flushPendingLiveMessages() {
        val opened = conversationFlow.value ?: return

        if (
            opened.status != ConversationStatus.Ready ||
            opened.loadingOlder ||
            pendingLiveMessages.isEmpty()
        ) return

        val merged = mergeConversationMessages(
            opened.messages,
            pendingLiveMessages.values.toList()
        )

        pendingLiveMessages.clear()

        conversationFlow.value = opened.copy(
            messages = merged
        ).closeEditWithRemovedRow().clearReplyWithRemovedRow()

        NetDiagnostics.write(
            "CONVERSATION_LIVE BUFFER_FLUSH"
        )
    }


    fun updateComposerMarks(scope: ConversationComposerScope, marks: List<TextMark>) {
        val current = composerState(scope) ?: return
        if (current.sending || marks.size > 128 || marks.any { !MessageFeatures.valid(current.draft, it) }) return
        if (current.editing == null) draftMarks[current.chat.id] = marks
        conversationFlow.value = current.copy(marks = marks)
    }

    fun insertComposerEmojiForDraft(
        scope: ConversationComposerScope,
        originalText: String,
        insertion: ComposerEmojiInsertion.Applied
    ): Boolean {
        val current = composerState(scope) ?: return false
        if (originalText != current.draft ||
            current.status != ConversationStatus.Ready || current.sending || current.chat.id in sendingChats ||
            insertion.text.length > 4096 || !insertion.hint.matches(originalText, insertion.text)
        ) return false
        updateDraft(insertion.text, insertion.hint)
        return true
    }

    fun updateComposerDraft(scope: ConversationComposerScope, text: String, hint: ComposerEditHint?) {
        val current = composerState(scope) ?: return
        if (!current.sending) updateDraft(text, hint)
    }

    private fun updateDraft(text: String, hint: ComposerEditHint?) {
        val current = conversationFlow.value ?: return

        if (text.length > 4096) return
        if (current.chat.id in sendingChats) return

        val marks = adjustMarks(current.draft, text, current.marks, hint)
        if (current.editing != null) {
            conversationFlow.value = current.copy(draft = text, marks = marks)
            return
        }

        if (marks.isEmpty()) draftMarks.remove(current.chat.id) else draftMarks[current.chat.id] = marks
        if (text.isEmpty()) {
            drafts.remove(current.chat.id)
        } else {
            drafts[current.chat.id] = text
        }

        conversationFlow.value = current.copy(
            draft = text, marks = marks,
            sendError =
                if (current.sendUnconfirmed)
                    current.sendError
                else null
        )
    }

    private fun appendConfirmedMessages(
        chatId: String,
        incoming: List<ConversationMessage>
    ) {
        val opened = conversationFlow.value ?: return

        if (opened.chat.id != chatId) return

        val merged = mergeConversationMessages(opened.messages, incoming)

        conversationFlow.value = opened.copy(
            messages = merged,
            scrollToBottomVersion =
                opened.scrollToBottomVersion + 1
        )
    }

    fun acknowledgeUnconfirmed() {
        val current = conversationFlow.value ?: return

        if (!current.sendUnconfirmed) return

        unconfirmedDrafts.remove(current.chat.id)
        unconfirmedClientIds.remove(current.chat.id)
        standalonePending.remove(current.chat.id)
        updatePollSubmission(current.chat.id) { it.historyChecked(confirmed = false) }

        conversationFlow.value = current.copy(
            sendUnconfirmed = false,
            sendError = null
        )
    }

    internal data class FileTransferKey(
        val chatId: String,
        val messageId: String,
        val fileId: String
    )

    internal class FileTransfer(
        val state: FileTransferState,
        val progress: Float? = null,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long? = null,
        val downloadedFile:
            AttachmentFileLoader.DownloadedFile? = null
    )

    private val fileTransfers =
        kotlinx.coroutines.flow.MutableStateFlow<
            Map<FileTransferKey, FileTransfer>
        >(emptyMap())

    val fileTransferStates:
        kotlinx.coroutines.flow.StateFlow<
            Map<FileTransferKey, FileTransfer>
        >
        get() = fileTransfers

    private val fileDownloadJobs = mutableMapOf<FileTransferKey, Job>()
    private var downloadedFileValidation: Job? = null

    private val resolvingFiles =
        mutableSetOf<FileTransferKey>()

    fun revalidateActiveDownloadedFiles() {
        downloadedFileValidation?.cancel()
        downloadedFileValidation = null
        val chatId = conversationFlow.value?.chat?.id ?: return
        val generation = conversationGeneration
        val snapshot = fileTransfers.value.filter { (key, transfer) ->
            key.chatId == chatId && transfer.state == FileTransferState.Downloaded
        }
        if (snapshot.isEmpty()) return

        downloadedFileValidation = viewModelScope.launch {
            val missing = withContext(Dispatchers.IO) {
                missingDownloadedFileRecords(snapshot) { transfer ->
                    ensureActive()
                    transfer.downloadedFile?.let { DownloadedFilePresence(it.file, it.size) }
                }
            }
            if (generation != conversationGeneration || conversationFlow.value?.chat?.id != chatId || missing.isEmpty()) return@launch
            fileTransfers.update { current -> pruneMissingDownloadedFiles(current, missing) }
        }
    }

    /** The ordinary Save action already observed this exact local copy missing or truncated. */
    fun invalidateMissingDownloadedFile(downloaded: AttachmentFileLoader.DownloadedFile) {
        val chatId = conversationFlow.value?.chat?.id ?: return
        val missing = fileTransfers.value.filter { (key, transfer) ->
            key.chatId == chatId && transfer.state == FileTransferState.Downloaded && transfer.downloadedFile === downloaded
        }
        if (missing.isNotEmpty()) fileTransfers.update { current -> pruneMissingDownloadedFiles(current, missing) }
    }

    private fun updateFileTransfer(
        key: FileTransferKey,
        transfer: FileTransfer
    ) {

        fileTransfers.update { current ->
            current + (key to transfer)
        }
    }

    fun requestFileDownload(
        messageId: String,
        attachment: ChatAttachment.File,
        context: android.content.Context
    ) {

        val opened =
            conversationFlow.value ?: return

        if (
            opened.status != ConversationStatus.Ready
        ) return

        val message =
            opened.messages.firstOrNull {
                it.id == messageId
            } ?: return

        if (message.removed) return

        val actualAttachment =
            message.attachments
                .filterIsInstance<ChatAttachment.File>()
                .firstOrNull {
                    it.id == attachment.id
                } ?: return

        val key = FileTransferKey(
            chatId = opened.chat.id,
            messageId = message.id,
            fileId = actualAttachment.id.toString()
        )

        val previous =
            fileTransfers.value[key]

        if (
            previous?.state ==
                FileTransferState.Downloaded
        ) {

            val cached = previous.downloadedFile

            if (
                cached != null &&
                cached.file.isFile &&
                cached.file.length() == cached.size
            ) {

                NetDiagnostics.write(
                    "FILE_ACTION CACHE_READY"
                )

                AttachmentFileOpener.open(
                    context = context,
                    downloaded = cached
                )

                return
            }

            fileTransfers.update { current ->
                pruneMissingDownloadedFiles(current, mapOf(key to previous))
            }

            NetDiagnostics.write(
                "FILE_ACTION CACHE_MISSING"
            )
            actionNotice("Файл удалён из кеша. Скачайте его заново.")
            return
        }

        if (!resolvingFiles.add(key)) return

        val appContext =
            context.applicationContext

        updateFileTransfer(
            key,
            FileTransfer(
                state = FileTransferState.Downloading,
                totalBytes = actualAttachment.size
            )
        )

        fileDownloadJobs[key] = viewModelScope.launch {

            var completed = false

            try {

                NetDiagnostics.write(
                    "FILE_ACTION START"
                )

                val result =
                    repository.resolveFileDownload(
                        chat = opened.chat,
                        message = message,
                        attachment = actualAttachment
                    )

                if (result == null) {

                    updateFileTransfer(
                        key,
                        FileTransfer(
                            state =
                                FileTransferState.Failed
                        )
                    )

                    return@launch
                }

                NetDiagnostics.write(
                    "FILE_ACTION URL_READY"
                )

                val downloaded =
                    AttachmentFileLoader.download(
                        context = appContext,
                        url = result.url,
                        displayName =
                            actualAttachment.name,
                        expectedSize =
                            actualAttachment.size,
                        onProgress = { progress ->

                            updateFileTransfer(
                                key,
                                FileTransfer(
                                    state =
                                        FileTransferState.Downloading,
                                    progress =
                                        progress.fraction,
                                    downloadedBytes =
                                        progress.downloaded,
                                    totalBytes =
                                        progress.total
                                )
                            )
                        }
                    )

                if (downloaded == null) {

                    updateFileTransfer(
                        key,
                        FileTransfer(
                            state =
                                FileTransferState.Failed
                        )
                    )

                    NetDiagnostics.write(
                        "FILE_ACTION FAILED"
                    )

                    return@launch
                }

                updateFileTransfer(
                    key,
                    FileTransfer(
                        state =
                            FileTransferState.Downloaded,
                        progress = 1f,
                        downloadedBytes =
                            downloaded.size,
                        totalBytes =
                            downloaded.size,
                        downloadedFile =
                            downloaded
                    )
                )

                completed = true

                NetDiagnostics.write(
                    "FILE_ACTION COMPLETE"
                )

            } catch (error: CancellationException) {

                throw error

            } catch (_: Exception) {

                updateFileTransfer(
                    key,
                    FileTransfer(
                        state =
                            FileTransferState.Failed
                    )
                )

                NetDiagnostics.write(
                    "FILE_ACTION FAILED"
                )

            } finally {

                resolvingFiles.remove(key)
                fileDownloadJobs.remove(key)

                if (
                    !completed &&
                    fileTransfers.value[key]?.state ==
                        FileTransferState.Downloading
                ) {

                    updateFileTransfer(
                        key,
                        FileTransfer(
                            state =
                                FileTransferState.Available
                        )
                    )
                }
                // Reserving quota for this attempt may have evicted other completed documents.
                revalidateActiveDownloadedFiles()
            }
        }
    }

    private val outgoingAttachmentsFlow =
        kotlinx.coroutines.flow.MutableStateFlow<
            Map<String, List<OutgoingAttachment>>
        >(emptyMap())

    val outgoingAttachments:
        kotlinx.coroutines.flow.StateFlow<
            Map<String, List<OutgoingAttachment>>
        >
        get() = outgoingAttachmentsFlow

    private val preparingAttachments = AttachmentPreparationSlot()
    private var attachmentPreparationJob: Job? = null
    private val attachmentPickerLifetime = UUID.randomUUID().toString()

    private val preparingAttachmentChatsFlow =
        kotlinx.coroutines.flow.MutableStateFlow<
            Set<String>
        >(emptySet())

    val preparingAttachmentChats:
        kotlinx.coroutines.flow.StateFlow<Set<String>>
        get() = preparingAttachmentChatsFlow

    fun attachmentPickerScope(): AttachmentPickerScope? {
        val opened = conversationFlow.value ?: return null
        val screen = state.value
        if (!screen.hasSnapshot || screen.connection == Connection.AuthorizationRequired || !opened.chat.canWriteMessages())
            return null
        return AttachmentPickerScope(attachmentPickerLifetime, screen.localAccountId, opened.chat.id, conversationGeneration)
    }

    private fun retireAttachmentPreparation() {
        if (!preparingAttachments.retire()) return
        val previous = attachmentPreparationJob
        attachmentPreparationJob = null
        preparingAttachmentChatsFlow.value = emptySet()
        // A provider can ignore interruption. The departed opening no longer owns the result or spinner.
        previous?.cancel()
    }

    fun prepareOutgoingAttachments(
        chatId: String,
        uris: List<android.net.Uri>,
        type: OutgoingAttachmentType,
        replaceExisting: Boolean = false,
        pickerRequest: AttachmentPickerRequest? = null,
        expectedExistingIds: Set<String>? = null
    ): Boolean {

        val opened =
            conversationFlow.value ?: return false

        val replacementIds = expectedExistingIds?.toSet()
        fun replacementStillExact() = !replaceExisting || matchesAttachmentReplacement(replacementIds,
            outgoingAttachmentsFlow.value[chatId].orEmpty().mapTo(hashSetOf()) { it.id })
        if (opened.chat.id != chatId || uris.isEmpty() || !replacementStillExact()) return false
        if (pickerRequest == null) {
            if (opened.status != ConversationStatus.Ready) return false
        } else {
            if (opened.sending || opened.editing != null || opened.sendUnconfirmed ||
                !pickerRequest.canStageLocally(attachmentPickerScope(), type, opened.status.attachmentPickerHistory())) return false
        }

        val attempt = preparingAttachments.begin(chatId, conversationGeneration) ?: return false
        preparingAttachmentChatsFlow.value = setOf(chatId)
        fun canPublish() = preparingAttachments.canPublish(attempt, conversationFlow.value?.chat?.id, conversationGeneration) &&
            (pickerRequest == null || pickerRequest.matches(attachmentPickerScope(), type)) && replacementStillExact()

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {

            try {

                val existing =
                    outgoingAttachmentsFlow.value[
                        chatId
                    ].orEmpty()

                val categoryConflict =
                    existing.any {
                        it.type != type
                    }

                if (
                    categoryConflict &&
                    !replaceExisting
                ) {

                    NetDiagnostics.write(
                        "ATTACHMENT_CATEGORY CONFLICT"
                    )

                    return@launch
                }

                val selectionBase =
                    if (replaceExisting) {
                        emptyList<OutgoingAttachment>()
                    } else {
                        existing
                    }

                val result =
                    AttachmentSelection.prepare(
                        context =
                            getApplication<android.app.Application>(),
                        uris = uris,
                        type = type,
                        existing = selectionBase
                    )

                if (!canPublish()) return@launch
                if (result == null) {
                    actionNotice("Чтение предыдущих файлов не завершилось. Попробуйте позже.")
                    return@launch
                }

                if (result.attachments.isNotEmpty()) {

                    if (replaceExisting) {

                        existing.forEach {
                            it.recording?.discard()
                            OutgoingPhotoThumbnails.remove(
                                it.id
                            )
                        }

                        NetDiagnostics.write(
                            "ATTACHMENT_CATEGORY REPLACED"
                        )
                    }

                    outgoingAttachmentsFlow.update { current ->

                        current + (
                            chatId to (
                                selectionBase +
                                    result.attachments
                            )
                        )
                    }
                }

                NetDiagnostics.write(
                    "ATTACHMENT_SELECTION COMPLETE " +
                        "accepted=${result.attachments.size} " +
                        "rejected=${result.rejected} alreadyAttached=${result.alreadyAttached}"
                )

                val feedback = result.feedback()
                if (pickerRequest != null && result.attachments.isNotEmpty() &&
                    conversationFlow.value?.status == ConversationStatus.Error) {
                    actionNotice((feedback ?: "Вложения добавлены.") + " Обновите историю, чтобы продолжить.")
                } else feedback?.let(::actionNotice)

            } catch (error: CancellationException) {

                throw error

            } catch (_: Exception) {

                NetDiagnostics.write(
                    "ATTACHMENT_SELECTION FAILED"
                )
                if (canPublish()) {
                    actionNotice("Не удалось подготовить вложения.")
                }

            } finally {

                if (preparingAttachments.finish(attempt)) {
                    attachmentPreparationJob = null
                    preparingAttachmentChatsFlow.value = emptySet()
                }
            }
        }
        attachmentPreparationJob = job
        if (!job.start()) {
            if (preparingAttachments.finish(attempt)) {
                attachmentPreparationJob = null
                preparingAttachmentChatsFlow.value = emptySet()
            }
            return false
        }
        return true
    }

    override fun onCleared() {
        retireAttachmentPreparation()
        outgoingAttachmentsFlow.value.values.flatten().forEach { it.recording?.discard() }
        super.onCleared()
    }

    fun stageVoice(chatId: String, clip: VoiceDraft): Boolean {
        val state = conversationFlow.value ?: return false
        if (state.chat.id != chatId || state.status != ConversationStatus.Ready || state.sending ||
            state.sendUnconfirmed || state.draft.isNotEmpty() || state.editing != null ||
            !state.chat.canWriteMessages() || chatId in preparingAttachments ||
            outgoingAttachmentsFlow.value[chatId].orEmpty().isNotEmpty()) return false
        val attachment = clip.attachment(getApplication<Application>())
        outgoingAttachmentsFlow.update { it + (chatId to listOf(attachment)) }
        return true
    }

    fun removeOutgoingAttachment(
        chatId: String,
        attachmentId: String
    ) {

        if (chatId in preparingAttachments) return

        val opened =
            conversationFlow.value ?: return

        if (
            opened.chat.id != chatId ||
            opened.sending
        ) return

        outgoingAttachmentsFlow.value[chatId]?.firstOrNull { it.id == attachmentId }?.recording?.discard()
        OutgoingPhotoThumbnails.remove(attachmentId)

        outgoingAttachmentsFlow.update { current ->

            val remaining =
                current[chatId].orEmpty().filterNot {
                    it.id == attachmentId
                }

            if (remaining.isEmpty()) {
                current - chatId
            } else {
                current + (chatId to remaining)
            }
        }
    }

    fun clearOutgoingAttachments(
        chatId: String
    ) {

        if (chatId in preparingAttachments) return

        outgoingAttachmentsFlow.value[
            chatId
                ].orEmpty().forEach {
            it.recording?.discard()
            OutgoingPhotoThumbnails.remove(
                it.id
            )
        }

        outgoingAttachmentsFlow.update {
            it - chatId
        }
    }

    data class UploadProgress(val fraction: Float, val processing: Boolean = false)

    private val uploadProgressFlow = MutableStateFlow<Map<String, UploadProgress>>(emptyMap())
    val uploadProgress = uploadProgressFlow.asStateFlow()
    private val uploadJobs = mutableMapOf<String, Job>()

    fun cancelUpload() {
        val chatId = conversationFlow.value?.chat?.id ?: return
        uploadJobs[chatId]?.cancel()
    }

    private fun ConversationState.clearRemovedReply(removed: ReplyTargetIntent): ConversationState {
        val target = reply?.let { ReplyTargetIntent(chat.id, it.id) } ?: return this
        return if (target.retainAfterRemoval(removed) == null) copy(reply = null) else this
    }

    private fun ConversationState.clearReplyWithRemovedRow(): ConversationState {
        val id = reply?.id ?: return this
        return if (messages.any { it.id == id && it.removed }) clearRemovedReply(ReplyTargetIntent(chat.id, id)) else this
    }

    fun beginReply(chatId: String, generation: Long, messageId: String) {
        val opened = conversationFlow.value ?: return
        if (opened.chat.id != chatId || conversationGeneration != generation || opened.sending ||
            opened.status != ConversationStatus.Ready || repository.hasObservedRemoval(chatId, messageId)) return
        val message = opened.messages.firstOrNull { it.id == messageId } ?: return
        if (!messageActionRights(opened.chat, message).reply) return
        conversationFlow.value = opened.copy(
            reply = message, editing = null,
            marks = draftMarks[opened.chat.id].orEmpty(),
            draft = if (opened.editing == null) opened.draft else drafts[opened.chat.id].orEmpty()
        )
    }

    private fun composerState(scope: ConversationComposerScope): ConversationState? =
        conversationFlow.value?.takeIf { scope.matches(it.chat.id, conversationGeneration, it.editing?.id, it.activeEditOpening) }

    private fun ConversationState.closeRemovedEdit(removedChatId: String, removedId: String): ConversationState {
        val ordinary = restoreOrdinaryDraftForRemovedEdit(chat.id, editing?.id, removedChatId, removedId,
            drafts[chat.id].orEmpty(), draftMarks[chat.id].orEmpty()) ?: return this
        return copy(editing = null, draft = ordinary.text, marks = ordinary.marks)
    }

    private fun ConversationState.closeEditWithRemovedRow(): ConversationState {
        val id = editing?.id ?: return this
        return if (messages.any { it.id == id && it.removed }) closeRemovedEdit(chat.id, id) else this
    }

    private fun ConversationState.resolveEditableMessage(id: String): ConversationMessage? =
        resolveLiveEditMessage(id, messages, repository.hasObservedRemoval(chat.id, id),
            ConversationMessage::id, ConversationMessage::removed)?.takeIf { messageActionRights(chat, it).edit }

    fun beginEdit(chatId: String, generation: Long, messageId: String) {
        val opened = conversationFlow.value ?: return
        if (opened.chat.id != chatId || generation != conversationGeneration ||
            opened.status != ConversationStatus.Ready || opened.sending || opened.editing?.id == messageId) return
        val message = opened.resolveEditableMessage(messageId) ?: return
        conversationFlow.value = opened.copy(editing = message, editOpening = opened.editOpening + 1L,
            reply = null, draft = message.text.orEmpty(), marks = message.extras.marks, sendError = null)
    }

    fun cancelComposerMode(scope: ConversationComposerScope) {
        if (composerState(scope) != null) cancelMessageMode()
    }

    private fun cancelMessageMode() {
        val opened = conversationFlow.value ?: return
        if (opened.sending) return
        conversationFlow.value = opened.copy(
            editing = null, reply = null,
            marks = draftMarks[opened.chat.id].orEmpty(),
            draft = if (opened.editing == null) opened.draft else drafts[opened.chat.id].orEmpty()
        )
    }

    private fun actionNotice(message: String) {
        android.widget.Toast.makeText(getApplication<Application>(), message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun operate(
        key: String,
        canNotify: () -> Boolean = { true },
        onBusyChange: (Boolean) -> Unit = {},
        operation: suspend () -> SendState?
    ): Boolean {
        if (key in uncertainOperations) {
            if (canNotify()) actionNotice("Операция уже могла выполниться. Проверьте историю.")
            return false
        }
        if (!busyMessageOperations.add(key)) return false
        onBusyChange(true)
        viewModelScope.launch {
            try {
                when (operation()) {
                    SendState.ACCEPTED, null -> Unit
                    SendState.REJECTED -> if (canNotify()) actionNotice("Сервер отклонил операцию.")
                    SendState.UNCONFIRMED -> {
                        uncertainOperations.add(key)
                        if (canNotify()) actionNotice("Операция не подтверждена. Проверьте историю.")
                    }
                }
            } finally {
                busyMessageOperations.remove(key)
                onBusyChange(false)
            }
        }
        return true
    }

    private fun editMessage(scope: ConversationComposerScope, opened: ConversationState) {
        val editId = scope.editId ?: return
        val chat = opened.chat
        val chatId = chat.id.toBigIntegerOrNull() ?: return
        val id = editId.toBigIntegerOrNull()?.takeIf { it.signum() > 0 } ?: return
        val text = opened.draft
        val marks = opened.marks
        val startingSession = state.value
        fun resolveLatest(sending: Boolean, forDispatch: Boolean = true): Pair<ConversationState, ConversationMessage>? {
            val current = composerState(scope) ?: return null
            val session = state.value
            if (session.sessionEpoch != startingSession.sessionEpoch || session.localAccountId != startingSession.localAccountId ||
                current.sending != sending || current.draft != text || current.marks != marks) return null
            if (forDispatch && (session.connection != Connection.Ready || current.status != ConversationStatus.Ready ||
                current.loadingOlder)) return null
            val message = current.resolveEditableMessage(editId) ?: return null
            return (current to message).takeIf { ChatSend.validContent(text, if (message.hasAttachments) 1 else 0) }
        }
        if (resolveLatest(sending = false) == null) return
        operate("edit:${chat.id}:$editId") {
            val queued = resolveLatest(sending = false)?.first ?: return@operate SendState.ACCEPTED // Local cancellation.
            conversationFlow.value = queued.copy(sending = true)
            try {
                val deniedLocally = AtomicBoolean(false)
                val dispatchBasis = AtomicReference<Pair<ConversationMessage, ConversationMessage?>?>()
                val (result, body) = repository.mutateMessageGuarded(
                    queued.chat, ChatMessageActions.EDIT, ChatMessageActions.editBody(chatId, id, text, marks)
                ) {
                    // This guard is checked again immediately before dispatch; keep its latest permitted basis.
                    val basis = resolveLatest(sending = true)?.second
                    if (basis == null) deniedLocally.set(true)
                    else dispatchBasis.set(basis to repository.observedEditMutation(chat.id, editId))
                    basis != null
                }
                if (result == SendState.ACCEPTED) {
                    // A late acknowledgement must not resurrect the removed row or the closed editor.
                    val (_, message) = resolveLatest(sending = true, forDispatch = false) ?: return@operate result
                    val fields = (body as? Value.Object)?.fields
                    val payload = (fields?.get("message") as? Value.Object)?.fields ?: fields.orEmpty()
                    val acknowledgedRevision = payload["updateTime"].chatNumericId()
                        ?.takeIf { it.signum() > 0 && it.bitLength() <= 63 }?.toLong()
                    dispatchBasis.get()?.let { (basis, initialObservedEdit) ->
                        // The observer can know of a newer edit before the visible history merges it.
                        val observedEdit = repository.observedEditMutation(chat.id, editId)
                        val canonicalRevision = listOfNotNull(message.revision, messageMutations[chat.id to editId]?.revision,
                            observedEdit?.revision).maxOrNull()
                        val merge = editAcknowledgementRevision(basis.revision, canonicalRevision, acknowledgedRevision,
                            canonicalContentChanged = basis.text != message.text || basis.extras.marks != message.extras.marks,
                            bufferedMutationChanged = observedEdit != initialObservedEdit)
                        if (merge is EditAcknowledgementRevision.Apply) {
                            val event = ConversationEvent(chat.id, message.copy(
                                text = (payload["text"] as? Value.Text)?.value ?: text,
                                extras = message.extras.copy(marks = marks),
                                edited = true, partial = true,
                                revision = merge.revision
                            ))
                            applyConversationEvent(event)
                            repository.updateActionPreview(event)
                        }
                    }
                    val current = composerState(scope)
                    if (current != null) {
                        conversationFlow.value = current.copy(editing = null, draft = drafts[chat.id].orEmpty(), marks = draftMarks[chat.id].orEmpty())
                    }
                }
                if (result == SendState.REJECTED && (deniedLocally.get() || composerState(scope) == null))
                    SendState.ACCEPTED else result
            } finally {
                val current = conversationFlow.value
                if (current?.chat?.id == chat.id && conversationGeneration == scope.generation && current.sending)
                    conversationFlow.value = current.copy(sending = false)
            }
        }
    }

    private fun deleteScope(chatId: String, screen: ChatScreen) =
        ConversationDeleteScope(chatId, conversationGeneration, screen.localAccountId, screen.sessionEpoch, deleteAccountLifetime)

    fun renderedDeleteScope(shown: ConversationState, accountId: String?, sessionEpoch: Long): ConversationDeleteScope? {
        if (conversationFlow.value !== shown) return null
        val screen = state.value
        return deleteScope(shown.chat.id, screen).takeIf {
            screen.hasSnapshot && it.sameSession(accountId, sessionEpoch, deleteAccountLifetime)
        }
    }

    fun deleteMessages(intent: ConfirmedConversationDelete) {
        val scope = intent.scope
        fun sameSession(screen: ChatScreen) =
            screen.hasSnapshot && scope.sameSession(screen.localAccountId, screen.sessionEpoch, deleteAccountLifetime)
        fun sameOpening() = conversationFlow.value?.chat?.id == scope.chatId &&
            scope.opening == conversationGeneration && sameSession(state.value)
        fun reportLocalCancellation() {
            if (sameOpening()) actionNotice("Удаление не выполнено. Выберите сообщения заново.")
        }
        fun resolveLatest(): Chat? {
            val opened = conversationFlow.value ?: return null
            val screen = state.value
            if (!sameSession(screen) || screen.connection != Connection.Ready || opened.status != ConversationStatus.Ready)
                return null
            val chat = screen.chats.singleOrNull { it.id == scope.chatId } ?: return null
            return chat.takeIf {
                intent.resolve(deleteScope(opened.chat.id, screen), opened.messages, ConversationMessage::id,
                    ConversationMessage::removed, { id -> repository.hasObservedRemoval(scope.chatId, id) }
                ) { message, forEveryone ->
                    val rights = messageActionRights(chat, message)
                    rights.delete && (!forEveryone || rights.deleteForEveryone)
                } != null
            }
        }
        val chatId = scope.chatId.toBigIntegerOrNull()
        val ids = intent.numericIds
        if (chatId == null || ids == null || resolveLatest() == null) {
            reportLocalCancellation()
            return
        }
        val operationKey = "delete:${scope.accountLifetime}:${scope.accountId}:${scope.chatId}:${ids.sorted().joinToString(",")}"
        operate(operationKey, canNotify = ::sameOpening) {
            val chat = resolveLatest()
            if (chat == null) {
                reportLocalCancellation()
                return@operate null
            }
            val dispatched = AtomicBoolean(false)
            try {
                val (result) = repository.mutateMessageGuarded(
                    chat, ChatMessageActions.DELETE, ChatMessageActions.deleteBody(chatId, ids, !intent.forEveryone),
                    onDispatch = {
                        localDeletesInFlight.add(intent)
                        dispatched.set(true)
                    }
                ) { resolveLatest() != null }
                if (!dispatched.get()) {
                    reportLocalCancellation()
                    return@operate null
                }
                if (!sameSession(state.value)) return@operate null
                if (result == SendState.ACCEPTED) {
                    intent.messageIds.forEach { id ->
                        val event = ConversationEvent(chat.id, ConversationEvents.removed(id))
                        applyConversationEvent(event, locallyDeleted = true)
                        repository.updateActionPreview(event)
                    }
                    val current = conversationFlow.value
                    if (current?.chat?.id == chat.id &&
                        (current.editing?.id?.let { it in intent } == true || current.reply?.id?.let { it in intent } == true)) {
                        cancelMessageMode()
                    }
                }
                result
            } finally {
                localDeletesInFlight.remove(intent)
            }
        }
    }

    fun renderedForwardScope(shown: ConversationState, accountId: String?, opening: Long): ForwardSourceScope? {
        val screen = state.value
        if (!screen.hasSnapshot || screen.localAccountId != accountId || conversationFlow.value !== shown ||
            opening != conversationGeneration) return null
        return ForwardSourceScope(shown.chat.id, opening, accountId)
    }

    fun forwardMessages(source: ForwardSourceScope, messageIds: Set<String>, destinationId: String,
                        standalone: Boolean): ForwardSubmission? {
        val opened = conversationFlow.value ?: return null
        val snapshot = state.value
        val currentScope = ForwardSourceScope(opened.chat.id, conversationGeneration, snapshot.localAccountId)
        if (!snapshot.hasSnapshot || opened.status != ConversationStatus.Ready || source != currentScope) return null
        if (!source.canConfirm(currentScope, snapshot.connection == Connection.Ready)) {
            actionNotice("Дождитесь подключения, чтобы переслать сообщения.")
            return null
        }
        val chat = opened.chat
        val selected = opened.messages.filter { it.id in messageIds }
        if (selected.isEmpty() || selected.size != messageIds.size || selected.map { it.id }.toSet() != messageIds ||
            selected.any { !messageActionRights(chat, it).forward || repository.hasObservedRemoval(chat.id, it.id) }) return null
        val recipient = ForwardRecipientSelection(destinationId)
        fun resolveRecipient(current: ChatScreen) =
            recipient.resolve(current.chats, Chat::id, Chat::canWriteMessages).recipient
        val currentDestination = resolveRecipient(snapshot)
        if (currentDestination == null) {
            actionNotice("Этот чат больше недоступен для пересылки.")
            return null
        }
        fun sameForwardSession(current: ChatScreen): Boolean =
            current.sessionEpoch == snapshot.sessionEpoch && current.localAccountId == snapshot.localAccountId &&
                current.hasSnapshot && current.connection == Connection.Ready

        val submission = ForwardSubmission(messageIds)
        fun canDispatch(messageId: String): Boolean {
            val current = state.value
            if (!sameForwardSession(current) || resolveRecipient(current) == null) return false
            val visibleSource = conversationFlow.value?.takeIf { it.chat.id == chat.id }
            if (!standalone && submission.attempt.phase == ForwardDispatchPhase.Queued &&
                (visibleSource == null || conversationGeneration != source.opening)) return false
            val visibleRemovals = visibleSource?.messages.orEmpty().asSequence().filter { it.removed }
                .map(ConversationMessage::id).toSet()
            return submission.attempt.allowsNext(messageId) { id ->
                id in visibleRemovals || repository.hasObservedRemoval(chat.id, id)
            } && sameForwardSession(state.value)
        }
        val key = "forward:${chat.id}:${currentDestination.id}:${selected.joinToString(",") { it.id }}"
        val admitted = operate(key) {
            try {
                val (count, result) = repository.forwardMessages(chat, currentDestination, selected,
                    dispatchAllowed = ::canDispatch, onDispatchAttempt = submission.attempt::markDispatchAttempt) { confirmed ->
                    if (sameForwardSession(state.value)) {
                        applyConversationEvent(ConversationEvent(currentDestination.id, confirmed))
                        repository.updateConfirmedPreview(currentDestination.id, confirmed)
                    }
                }
                if (submission.attempt.phase != ForwardDispatchPhase.Attempted) return@operate null
                if (currentDestination.isSelf && result == SendState.ACCEPTED && count == selected.size) {
                    actionNotice("Сохранено в избранном")
                }
                if (count > 0 && result != SendState.ACCEPTED) {
                    uncertainOperations.add(key)
                    actionNotice("Переслано: $count из ${selected.size}. Проверьте чат назначения.")
                }
                result
            } finally {
                if (submission.attempt.finishWithoutAttempt() && standalone && state.value.localAccountId == source.accountId) {
                    actionNotice("Пересылка не началась.")
                }
            }
        }
        return submission.takeIf { admitted }
    }

    fun sendCurrentMessage(scope: ConversationComposerScope, reply: ReplyTargetIntent?) {
        val opened = composerState(scope) ?: return
        if (scope.editId == null) sendMessage(scope, reply) else editMessage(scope, opened)
    }
    fun sendWithOptions(chatId: String, generation: Long, reply: ReplyTargetIntent?, delivery: Delivery) =
        sendMessage(ConversationComposerScope(chatId, generation, null), reply, delivery = delivery)

    fun sendPoll(chatId: String, generation: Long, reply: ReplyTargetIntent?, poll: Value.Object) {
        if (pollSubmissionsFlow.value[chatId]?.canSubmit == false) return
        if (pollDraftTarget(chatId) == null) return
        if (state.value.connection != Connection.Ready) {
            updatePollSubmission(chatId) { it.start(available = false) }
            return
        }
        sendMessage(ConversationComposerScope(chatId, generation, null), reply, poll = poll)
    }

    fun sendSticker(chatId: String, generation: Long, reply: ReplyTargetIntent?, sticker: Sticker) =
        sendMessage(ConversationComposerScope(chatId, generation, null), reply, sticker = sticker)

    private fun sendMessage(
        scope: ConversationComposerScope, requestedReply: ReplyTargetIntent?, sticker: Sticker? = null,
        poll: Value.Object? = null, delivery: Delivery = Delivery()
    ) {
        val current = composerState(scope) ?: return
        val chat = current.chat
        val chatId = chat.id
        val standalone = sticker != null || poll != null
        fun refusePoll() {
            if (poll != null) updatePollSubmission(chatId) { it.start(available = false) }
        }
        if (current.editing != null || sticker != null && sticker.id <= 0) return refusePoll()
        if (poll != null && (!chat.canWriteMessages() || !ChatTools.validPoll(poll))) return refusePoll()
        if (delivery.whenMillis != null && delivery.whenMillis <= System.currentTimeMillis()) {
            actionNotice("Выберите время в будущем.")
            return
        }
        val text = if (!standalone) current.draft else ""
        val startingSession = state.value
        fun replyDecision(active: ConversationState?): ReplyDispatchDecision =
            replyDispatchDecision(requestedReply, active?.chat?.id, active?.reply?.id) { target ->
                active?.messages?.any { it.id == target.messageId && it.removed } == true ||
                    repository.hasObservedRemoval(target.chatId, target.messageId)
            }
        fun reportMissingReply() {
            if (composerState(scope) == null || requestedReply == null) return
            val active = conversationFlow.value ?: return
            conversationFlow.value = active.clearRemovedReply(requestedReply)
            actionNotice("Сообщение для ответа удалено. Черновик сохранён.")
        }

        when (replyDecision(current)) {
            ReplyDispatchDecision.TargetRemoved -> { reportMissingReply(); return refusePoll() }
            ReplyDispatchDecision.ScopeChanged -> return refusePoll()
            ReplyDispatchDecision.Unquoted -> if (current.reply != null) return refusePoll()
            ReplyDispatchDecision.Reply -> Unit
        }
        val replyId = requestedReply?.let { it.messageId.toBigIntegerOrNull()?.takeIf { id -> id.signum() > 0 }
            ?: return refusePoll() }
        val replyRemovedWhileSending = AtomicBoolean(false)
        fun dispatchAllowed(): Boolean {
            if (requestedReply == null) return true
            val active = composerState(scope) ?: return false
            val latestSession = state.value
            if (startingSession.sessionEpoch != latestSession.sessionEpoch ||
                startingSession.localAccountId != latestSession.localAccountId) return false
            val decision = replyDecision(active)
            if (decision == ReplyDispatchDecision.TargetRemoved) replyRemovedWhileSending.set(true)
            return decision == ReplyDispatchDecision.Reply
        }
        val attachments = outgoingAttachmentsFlow.value[chatId].orEmpty()
        if (chatId in preparingAttachments) return refusePoll()

        if (
            current.status != ConversationStatus.Ready ||
            current.sending ||
            current.loadingOlder ||
            chat.kind !in setOf(
                ChatKind.DIALOG,
                ChatKind.GROUP
            ) ||
            !ChatSend.validContent(text, if (!standalone) attachments.size else 1)
        ) return refusePoll()

        if (unconfirmedDrafts.containsKey(chatId)) return refusePoll()

        val pollDraftAccount = if (poll != null) pollDraftTarget(chatId)?.account else null
        if (poll != null && pollDraftAccount == null) return refusePoll()
        if (!sendingChats.add(chatId)) return refusePoll()
        if (poll != null) updatePollSubmission(chatId) { it.start(available = true) }

        conversationFlow.value = current.copy(
            sending = true,
            sendError = null
        )

        fun completePoll(result: PollSubmission.Result) {
            if (poll == null || !isCurrentPollDraftAccount(pollDraftAccount)) return
            if (result == PollSubmission.Result.Accepted && currentPollSubmission(chatId) == PollSubmission.Sending)
                clearAcceptedPollDraft(pollDraftAccount, chatId)
            updatePollSubmission(chatId) { it.complete(result) }
        }

        fun keepUnknownPoll() {
            if (poll == null || !isCurrentPollDraftAccount(pollDraftAccount) ||
                pollSubmissionsFlow.value[chatId] != PollSubmission.Sending
            ) return
            standalonePending.add(chatId)
            unconfirmedDrafts[chatId] = ""
            unconfirmedClientIds.remove(chatId)
            val active = conversationFlow.value
            if (active?.chat?.id == chatId) {
                conversationFlow.value = active.copy(
                    sendError = "Отправка не подтверждена. Проверьте историю перед повторной отправкой.",
                    sendUnconfirmed = true
                )
            }
            completePoll(PollSubmission.Result.Unconfirmed)
        }

        val job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                yield()
                val response = if (poll != null) {
                    if (!isCurrentPollDraftAccount(pollDraftAccount)) return@launch
                    repository.sendText(chat, "", listOf(poll), replyId = replyId,
                        dispatchAllowed = { isCurrentPollDraftAccount(pollDraftAccount) && dispatchAllowed() })
                } else if (sticker != null) {
                    repository.sendText(chat, "", listOf(MessageFeatures.stickerBody(sticker.id)), replyId = replyId,
                        dispatchAllowed = ::dispatchAllowed)
                } else if (attachments.isEmpty()) {
                    repository.sendText(chat, text, replyId = replyId, marks = current.marks, delivery = delivery,
                        dispatchAllowed = ::dispatchAllowed)
                } else {
                    repository.sendWithAttachments(
                        getApplication<Application>(), chat, text, attachments,
                        onProgress = { fraction, processing ->
                            val progress = UploadProgress(fraction, processing)
                            uploadProgressFlow.update { it + (chatId to progress) }
                        },
                        onSending = {
                            uploadJobs.remove(chatId)
                            uploadProgressFlow.update { it - chatId }
                        },
                        replyId = replyId, marks = current.marks, delivery = delivery,
                        dispatchAllowed = ::dispatchAllowed
                    )
                }

                if (poll != null && !isCurrentPollDraftAccount(pollDraftAccount)) return@launch
                val result = response.state
                if (result == SendState.REJECTED && replyRemovedWhileSending.get()) {
                    completePoll(PollSubmission.Result.Rejected)
                    reportMissingReply()
                    return@launch
                }

                when (result) {
                    SendState.ACCEPTED,
                    SendState.REJECTED -> {
                        unconfirmedDrafts.remove(chatId)
                        unconfirmedClientIds.remove(chatId)
                        standalonePending.remove(chatId)
                    }

                    SendState.UNCONFIRMED -> {
                        if (standalone) standalonePending.add(chatId)
                        unconfirmedDrafts[chatId] = text
                        response.clientId?.let { unconfirmedClientIds[chatId] = it }
                    }
                }

                val errorMessage = when (result) {
                    SendState.ACCEPTED -> null

                    SendState.REJECTED ->
                        "Сообщение не отправлено."

                    SendState.UNCONFIRMED ->
                        "Отправка не подтверждена. Проверьте историю перед повторной отправкой."
                }

                if (result == SendState.ACCEPTED) {
                    if (!standalone && attachments.isNotEmpty()) clearOutgoingAttachments(chatId)
                    if (!standalone && drafts[chatId] == text) {
                        draftMarks.remove(chatId)
                        drafts.remove(chatId)
                    }
                }

                val active = conversationFlow.value

                if (active?.chat?.id == chatId) {
                    conversationFlow.value = active.copy(
                        draft = drafts[chatId].orEmpty(), marks = draftMarks[chatId].orEmpty(),
                        reply = if (result == SendState.ACCEPTED) null else active.reply,
                        sending = false,
                        sendError = errorMessage,
                        sendUnconfirmed =
                            unconfirmedDrafts.containsKey(chatId)
                    )
                }

                completePoll(when (result) {
                    SendState.ACCEPTED -> PollSubmission.Result.Accepted
                    SendState.REJECTED -> PollSubmission.Result.Rejected
                    SendState.UNCONFIRMED -> PollSubmission.Result.Unconfirmed
                })

                if (result == SendState.ACCEPTED && delivery.whenMillis != null) {
                    actionNotice("Сообщение запланировано.")
                    return@launch
                }
                val delivered = response.message?.takeUnless { poll != null && it.extras.poll == null }?.let { msg ->
                    if (msg.removed) msg else msg.copy(
                        hasAttachments = msg.hasAttachments || standalone,
                        extras = msg.extras.copy(
                            sticker = msg.extras.sticker ?: sticker,
                            marks = msg.extras.marks.ifEmpty { if (!standalone && msg.text == text) current.marks else emptyList() }
                        )
                    )
                }
                if (result == SendState.ACCEPTED) {
                    delivered?.let {
                        rememberConversationEvent(ConversationEvent(chatId, it))
                        repository.updateConfirmedPreview(chatId, it)
                    }
                }

                if (
                    result == SendState.ACCEPTED &&
                    conversationFlow.value?.chat?.id == chatId
                ) {
                    val confirmed = delivered

                    if (confirmed != null) {
                        appendConfirmedMessages(
                            chatId,
                            listOf(confirmed)
                        )

                        NetDiagnostics.write(
                            "CHAT_SEND DIRECT_INSERT"
                        )

                    } else {
                        // Fallback only if the server
                        // response lacks message data.

                        NetDiagnostics.write(
                            "CHAT_SEND HISTORY_FALLBACK"
                        )

                        try {
                            val latest =
                                repository.loadHistory(chat)

                            appendConfirmedMessages(
                                chatId,
                                latest
                            )

                        } catch (
                            error: CancellationException
                        ) {
                            throw error

                        } catch (_: Exception) {
                            val opened =
                                conversationFlow.value

                            if (
                                opened?.chat?.id == chatId
                            ) {
                                conversationFlow.value =
                                    opened.copy(
                                        sendError =
                                            "Сообщение отправлено, но историю не удалось обновить."
                                    )
                            }
                        }
                    }
                }

            } catch (error: CancellationException) {
                keepUnknownPoll()
                throw error
            } catch (_: Exception) {
                keepUnknownPoll()
                val opened = conversationFlow.value
                if (poll == null && opened?.chat?.id == chatId) {
                    conversationFlow.value = opened.copy(
                        sendError = "Не удалось загрузить вложения. Попробуйте снова."
                    )
                }
            } finally {
                uploadJobs.remove(chatId)
                uploadProgressFlow.update { it - chatId }
                sendingChats.remove(chatId)

                val active = conversationFlow.value

                if (
                    active?.chat?.id == chatId &&
                    active.sending
                ) {
                    conversationFlow.value = active.copy(
                        sending = false
                    )
                }
            }
        }
        if (poll == null && attachments.isNotEmpty()) {
            uploadJobs[chatId] = job
            uploadProgressFlow.update { it + (chatId to UploadProgress(0f)) }
        }
    }


    fun openChat(chat: Chat) {
        cancelPendingRead()
        cancelReactionReads()
        historyWork?.cancel()
        pendingLiveMessages.clear()

        val generation = ++conversationGeneration
        retireAttachmentPreparation()

        val cached = previews.get(chat.id)
        val preview = if (cached.isEmpty()) emptyList() else {
            val joined = ConversationMerge.merge(cached, recentMessages(chat.id))
            joined.mapNotNull { item ->
                val key = chat.id to item.id
                val updated = messageMutations[key]?.let { ConversationMerge.reconcile(item, it) } ?: item
                val reaction = reactionUpdates[key]
                when {
                    updated.removed && updated.partial -> null
                    reaction == null || updated.removed -> updated
                    else -> updated.copy(extras = updated.extras.copy(reactions = reaction))
                }
            }.takeLast(20)
        }
        reactionUpdates.keys.removeAll { it.first == chat.id }
        val loading = ConversationState(
            chat = chat,
            messages = preview,
            status = if (preview.isEmpty()) ConversationStatus.Loading else ConversationStatus.Ready,
            refreshing = preview.isNotEmpty(),
            draft = drafts[chat.id].orEmpty(), marks = draftMarks[chat.id].orEmpty(),
            sending = chat.id in sendingChats,
            sendUnconfirmed =
                unconfirmedDrafts.containsKey(chat.id),
            sendError =
                if (unconfirmedDrafts.containsKey(chat.id))
                    "Отправка не подтверждена. Проверьте историю."
                else null
        )

        conversationFlow.value = loading
        revalidateActiveDownloadedFiles()

        historyWork = viewModelScope.launch {
            try {
                val latestChat =
                    state.value.chats.firstOrNull {
                        it.id == chat.id
                    } ?: chat

                val messages = repository.loadHistory(
                    latestChat
                )

                val active = conversationFlow.value

                if (
                    generation == conversationGeneration &&
                    active?.chat?.id == chat.id &&
                    (active.status == ConversationStatus.Loading || active.refreshing)
                ) {
                    conversationFlow.value = active.copy(
                        status = ConversationStatus.Ready,
                        refreshing = false,
                        messages = mergeConversationMessages(
                            keepPreviewReactions(active.messages, messages),
                            recentMessages(chat.id)
                        )
                    ).closeEditWithRemovedRow().clearReplyWithRemovedRow()

                    flushPendingLiveMessages()
                    loadReactions(latestChat, messages)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                val active = conversationFlow.value

                if (
                    generation == conversationGeneration &&
                    active?.chat?.id == chat.id &&
                    (active.status == ConversationStatus.Loading || active.refreshing)
                ) {
                    conversationFlow.value = active.copy(
                        status = ConversationStatus.Error, refreshing = false, messages = emptyList(),
                        error = "Не удалось загрузить сообщения."
                    )
                }
            }
        }
    }

    fun loadOlder() {
        val current = conversationFlow.value ?: return
        val generation = conversationGeneration

        if (
            current.status != ConversationStatus.Ready ||
            current.loadingOlder ||
            !current.hasMore ||
            historyWork?.isActive == true
        ) return

        val oldest = current.messages.firstNotNullOfOrNull { it.time?.takeIf { time -> time > 0 } }

        if (oldest == null) {
            conversationFlow.value = current.copy(
                hasMore = false
            )
            return
        }

        val loading = current.copy(
            loadingOlder = true,
            olderError = false
        )

        conversationFlow.value = loading

        historyWork = viewModelScope.launch {
            try {
                val older = repository.loadHistory(
                    current.chat,
                    oldest
                )

                val active = conversationFlow.value
                    ?: return@launch

                if (
                    generation != conversationGeneration ||
                    active.chat.id != current.chat.id
                ) {
                    return@launch
                }

                val page = withContext(Dispatchers.Default) {
                    HistoryPagination.merge(active.messages, older, oldest)
                }
                val currentPage = conversationFlow.value ?: return@launch
                if (generation != conversationGeneration || currentPage.chat.id != current.chat.id) return@launch

                val merged = mergeConversationMessages(page.messages,
                    if (currentPage.messages === active.messages) emptyList() else currentPage.messages)
                val earlier = page.hasMore

                conversationFlow.value = currentPage.copy(
                    messages = merged,
                    loadingOlder = false,
                    hasMore = earlier,
                    olderError = false
                ).closeEditWithRemovedRow().clearReplyWithRemovedRow()

                flushPendingLiveMessages()
                loadReactions(current.chat, older)

            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                val active = conversationFlow.value

                if (
                    generation == conversationGeneration &&
                    active?.chat?.id == current.chat.id
                ) {
                    conversationFlow.value = active.copy(
                        loadingOlder = false,
                        olderError = true
                    )

                    flushPendingLiveMessages()
                }
            }
        }
    }

    fun retryHistory() {
        val chat = conversationFlow.value?.chat ?: return
        if (chat.id in preparingAttachments) {
            actionNotice("Дождитесь подготовки вложений или выйдите из чата, чтобы отменить её.")
            return
        }
        openChat(chat)
    }

    fun closeChat() {
        conversationFlow.value?.let(previews::remember)
        cancelPendingRead()
        conversationGeneration++
        retireAttachmentPreparation()
        downloadedFileValidation?.cancel()
        downloadedFileValidation = null
        cancelReactionReads()
        historyWork?.cancel()
        pendingLiveMessages.clear()
        historyWork = null
        conversationFlow.value = null
    }


    private fun recoverConversation(screen: ChatScreen) {
        val opened = conversationFlow.value ?: return
        val chat = screen.chats.firstOrNull { it.id == opened.chat.id } ?: opened.chat
        val generation = conversationGeneration
        cancelReactionReads()
        historyWork?.cancel()
        historyWork = viewModelScope.launch {
            try {
                val knownIds = opened.messages.map { it.id }.toHashSet()
                val fetched = mutableListOf<ConversationMessage>()
                val serverAnchor = chat.messageTime?.takeIf { it in 1 until Long.MAX_VALUE }?.plus(1)
                val initial = if (serverAnchor == null) repository.loadHistory(chat)
                    else repository.loadHistory(chat, serverAnchor)
                fetched.addAll(initial)
                var cursor = historyBefore(initial, serverAnchor ?: Long.MAX_VALUE)
                repeat(2) {
                    val boundary = cursor ?: return@repeat
                    if (knownIds.isEmpty() || fetched.any { it.id in knownIds }) return@repeat
                    val next = repository.loadHistory(chat, boundary)
                    fetched.addAll(next)
                    cursor = historyBefore(next, boundary)
                }
                val verifyIds = (listOfNotNull(opened.editing?.id, opened.reply?.id) +
                    opened.messages.asReversed().take(20).map { it.id }).distinct().take(20)
                if (verifyIds.isNotEmpty()) {
                    try {
                        fetched.addAll(repository.loadHistory(chat, knownIds = verifyIds))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Older servers may omit targeted history. Only explicit removals are applied.
                    }
                }
                val current = conversationFlow.value ?: return@launch
                if (generation != conversationGeneration || current.chat.id != chat.id ||
                    state.value.connection != Connection.Ready || state.value.sessionEpoch != screen.sessionEpoch) return@launch
                val cid = unconfirmedClientIds[chat.id]
                val refreshed = refreshExtras(current.messages, fetched)
                val latestChat = state.value.chats.find { it.id == chat.id } ?: chat
                val recovered = refreshedConversation(
                    current, latestChat, mergeConversationMessages(refreshed, fetched), cid,
                    fetched.any { it.outgoing && !it.removed && it.clientId != null && it.clientId == cid }
                )
                val confirmed = current.sendUnconfirmed && !recovered.sendUnconfirmed
                if (confirmed) {
                    if (unconfirmedDrafts[chat.id] == drafts[chat.id]) {
                        drafts.remove(chat.id)
                        draftMarks.remove(chat.id)
                    }
                    unconfirmedDrafts.remove(chat.id)
                    unconfirmedClientIds.remove(chat.id)
                    if (!standalonePending.remove(chat.id)) clearOutgoingAttachments(chat.id)
                    if (currentPollSubmission(chat.id) == PollSubmission.Unconfirmed)
                        clearAcceptedPollDraft(pollDraftTarget(chat.id)?.account, chat.id)
                    updatePollSubmission(chat.id) { it.historyChecked(confirmed = true) }
                }
                conversationFlow.value = recovered.copy(
                    refreshing = false,
                    marks = if (recovered.editing == null) draftMarks[chat.id].orEmpty() else recovered.marks,
                    draft = when {
                    confirmed || (current.editing != null && recovered.editing == null) -> drafts[chat.id].orEmpty()
                    else -> recovered.draft
                })
                flushPendingLiveMessages()
                loadReactions(chat, fetched)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                val current = conversationFlow.value
                if (generation == conversationGeneration && current?.chat?.id == chat.id) {
                    conversationFlow.value = current.copy(loadingOlder = false, refreshing = false,
                        sendError = current.sendError ?: "Не удалось обновить историю.")
                }
            }
        }
    }

    fun start() {
        backgroundPause?.cancel()
        backgroundPause = null
        if (work?.isActive == true) return
        launchSupervisor(retry = false)
    }

    fun stop() {
        backgroundPause?.cancel()
        backgroundPause = viewModelScope.launch {
            // Keep the pending challenge alive while its owner reads an SMS or confirmation email.
            delay(loginPauseMs(state.value.form, repository.passwordInProgress))
            cancelPendingRead()
            val active = work
            active?.cancelAndJoin()
            if (work === active && state.value.hasSnapshot) repository.markOffline()
        }
    }

    private fun launchSupervisor(retry: Boolean, before: suspend () -> Boolean = { true }) {
        val previous = work
        previous?.cancel()
        work = viewModelScope.launch {
            previous?.join()
            if (before()) supervisor.run(routes, repository::markOffline, repository::run, retry)
        }
    }

    fun retry() = launchSupervisor(retry = true)

    fun reset() {
        reactionResetGeneration++
        deleteAccountLifetime++
        val downloads = fileDownloadJobs.values.toList()
        downloads.forEach { it.cancel() }
        uploadJobs.values.toList().forEach { it.cancel() }
        closeChat()
        previews.clear()
        messageCatalog.people.clear()
        recentConversationEvents.clear()
        deletedPreviews.reset()
        deletedArchiveResetting = true
        deletedArchive.selectOwner(null, purge = true)
        enableArchiveMediaRetention(false)
        localDeletesInFlight.clear()
        messageMutations.clear()
        reactionUpdates.clear()
        draftMarks.clear()
        uncertainOperations.clear()
        outgoingAttachmentsFlow.value.values.flatten().forEach { it.recording?.discard() }
        outgoingAttachmentsFlow.value = emptyMap()
        OutgoingPhotoThumbnails.clear()
        unconfirmedDrafts.clear()
        unconfirmedClientIds.clear()
        standalonePending.clear()
        pollSubmissionsFlow.value = emptyMap()
        selectPollDraftAccount(null)
        launchSupervisor(retry = false) {
            downloads.joinAll()
            fileTransfers.value = emptyMap()
            drafts.clear()
            confirmedReadMessages.clear()
            if (!repository.clear()) return@launchSupervisor false
            observedEpoch = 0L
            withContext(Dispatchers.IO) {
                MediaCache.clear(getApplication<Application>(), accountReset = true)
                LocalChatPins.clear(getApplication<Application>())
            }
            true
        }
    }

    fun resendCode() = repository.resendCode()
    fun submit(form: AuthForm, value: String) = repository.submit(form, value)

    init {
        viewModelScope.launch {
            state.collect { screen ->
                if (screen.connection == Connection.AuthorizationRequired) selectPollDraftAccount(null)
                else if (screen.hasSnapshot) screen.localAccountId?.let(::selectPollDraftAccount)
                if (!screen.hasSnapshot) deletedArchiveResetting = false
                val owner = archiveOwner(screen)
                if (screen.connection == Connection.AuthorizationRequired) {
                    deletedPreviews.reset()
                    deletedArchive.selectOwner(null, purge = true)
                } else {
                    if (owner != null && deletedArchive.snapshot.value.owner?.let { it != owner } == true) {
                        deletedPreviews.reset()
                        AttachmentImageLoader.clearCompletedOriginals()
                        CompletedPlaybackOriginals.clear()
                    }
                    deletedArchive.selectOwner(owner)
                }
                enableArchiveMediaRetention(owner != null)
                if (screen.connection != Connection.Ready) {
                    cancelPendingRead()
                } else if (observedEpoch != screen.sessionEpoch) {
                    reactionUpdates.clear()
                    previews.clear()
                    observedEpoch = screen.sessionEpoch
                    viewModelScope.launch { AvatarImages.warm(getApplication<Application>(), screen.chats) }
                    if (conversationFlow.value != null) recoverConversation(screen)
                } else {
                    val open = conversationFlow.value ?: return@collect
                    val latest = screen.chats.find { it.id == open.chat.id } ?: return@collect
                    if (open.chat.pinnedMessage != latest.pinnedMessage) {
                        conversationFlow.value = open.copy(chat = latest)
                    }
                }
            }
        }
    }

    companion object {
        @Volatile internal var testRepository: ChatRepository? = null
    }
}

internal fun installationProfile(context: Context): DeviceProfile {
    val prefs = context.getSharedPreferences("mica-installation", Context.MODE_PRIVATE)
    val previous = prefs.getString("ids", null)?.split(',')
    val (device, instance) = if (previous?.size == 2) {
        UUID.fromString(previous[0]) to UUID.fromString(previous[1])
    } else {
        val ids = UUID.randomUUID() to UUID.randomUUID()
        check(prefs.edit().putString("ids", "${ids.first},${ids.second}").commit())
        ids
    }
    return installationProfile(device, instance)
}

internal fun installationProfile(device: UUID, instance: UUID): DeviceProfile =
    DeviceProfile(installationId = device, instanceId = instance, mobileClientType = "DESKTOP",
        appVersion = MicaApplication.VERSION, buildNumber = MicaApplication.BUILD)

private fun authorizationError(result: PhoneResult, code: String?): String {
    if (code == "client.unsupported-version") return "Сервер отклонил версию клиента."
    return when (result) {
    PhoneResult.CANCELLED -> "Время ожидания истекло."
    PhoneResult.INVALID_INPUT -> "Проверьте введённые данные."
    PhoneResult.INVALID_CODE -> "Неверный код."
    PhoneResult.EXPIRED -> "Срок действия кода истёк."
    PhoneResult.ACCESS_REQUIRED -> "Сервер требует дополнительного допуска."
    PhoneResult.REGISTRATION_REQUIRED -> "Для номера требуется регистрация."
    PhoneResult.ADDITIONAL_FACTOR_FAILED -> "Сервер отклонил пароль."
    PhoneResult.MALFORMED -> "Ответ сервера не распознан."
    else -> "Сервер отклонил вход."
    }
}

private fun networkFailure(error: Throwable): NetworkFailure? =
    generateSequence(error) { it.cause }.take(10).filterIsInstance<NetworkFailure>().firstOrNull()

private fun isRequestTimeout(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(10).any {
        it is TimeoutException || it is SocketTimeoutException ||
            (it is NetworkFailure && it.problem == NetworkProblem.TIMEOUT) ||
            (it is mica.protocol.ExchangeException && it.result == mica.protocol.ExchangeResult.TIMEOUT)
    }

private fun connectionError(error: Throwable, problem: NetworkProblem?): String {
    val causes = generateSequence(error) { it.cause }.take(10).toList()
    return when {
        problem == NetworkProblem.TIMEOUT || causes.any { it is TimeoutException || it is SocketTimeoutException ||
            it is mica.protocol.ExchangeException && it.result == mica.protocol.ExchangeResult.TIMEOUT } ->
            "Сервер не ответил вовремя."
        problem == NetworkProblem.APPLICATION_REJECTED ->
            "Сервер отклонил подключение."
        problem in setOf(NetworkProblem.FORMAT, NetworkProblem.SIZE, NetworkProblem.COMPRESSION, NetworkProblem.CAPACITY) -> "Ошибка формата или лимитов протокола."
        problem == NetworkProblem.DNS ->
            "Не удалось определить адрес сервера."
        problem in setOf(NetworkProblem.TCP, NetworkProblem.TRANSPORT, NetworkProblem.CLOSED) ->
            "Транспортное соединение недоступно или прервано."
        problem == NetworkProblem.TLS ->
            "Не удалось проверить защищённое соединение."
        causes.any { it is SessionStorageException || it is java.security.GeneralSecurityException } ->
            "Не удалось открыть защищённое хранилище."
        else -> "Нет соединения или произошла ошибка сеанса."
    }
}

internal fun List<Chat>.matching(query: String): List<Chat> {
    val search = ChatListQuery(query)
    return if (search.isEmpty) this else filter { search.matchesTitle(it.title) }
}


private fun formatChatTime(timestamp: Long?): String {
    if (timestamp == null || timestamp <= 0) return ""

    return runCatching {
        val zone = java.time.ZoneId.systemDefault()
        val date = java.time.Instant.ofEpochMilli(timestamp).atZone(zone)
        val now = java.time.ZonedDateTime.now(zone)

        val pattern = when {
            date.toLocalDate() == now.toLocalDate() -> "HH:mm"
            date.year == now.year -> "dd.MM"
            else -> "dd.MM.yy"
        }

        date.format(java.time.format.DateTimeFormatter.ofPattern(pattern))
    }.getOrDefault("")
}
