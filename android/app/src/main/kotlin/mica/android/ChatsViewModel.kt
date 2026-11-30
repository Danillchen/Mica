package mica.android

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mica.network.*
import mica.protocol.Value

internal enum class Connection(val title: String) {
    Connecting("Подключение…"), Restoring("Восстановление…"), Syncing("Обновление…"),
    Authorizing("Авторизация"), Reconnecting("Переподключение…"), Offline("Нет соединения"), Ready("Mica")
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
    val unreadLowerBound: Boolean = false
)
internal data class ChatScreen(
    val connection: Connection = Connection.Connecting,
    val chats: List<Chat> = emptyList(),
    val form: AuthForm? = null,
    val error: String? = null,
    val resetAvailable: Boolean = false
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
    private class Prompt(val form: AuthForm) {
        val values = ArrayBlockingQueue<CharArray>(1)
    }

    private val stateFlow = MutableStateFlow(ChatScreen())
    val state = stateFlow.asStateFlow()
    private val owner = Mutex()
    private val waiting = AtomicReference<Prompt?>()
    @Volatile private var network: Network? = null
    private var ownUserId: java.math.BigInteger? = null

    fun submit(form: AuthForm, input: String) {
        val prompt = waiting.get() ?: return
        synchronized(prompt) {
            if (prompt.form != form || !waiting.compareAndSet(prompt, null)) return
            val chars = input.toCharArray()
            if (!prompt.values.offer(chars)) chars.fill('\u0000')
        }
    }

    suspend fun run(retry: Boolean = false) = owner.withLock {
        var resetAvailable = true
        stateFlow.value = ChatScreen()
        try {
            runInterruptible(Dispatchers.IO) {
                val store = vault()
                val saved = store.load()
                resetAvailable = saved != null
                if (saved == null) {
                    var serverCode: String? = null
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
                        NetDiagnostics.write("$stage START")
                        val reply = active.request(request.opcode, request.body, 10000).get(11, TimeUnit.SECONDS)
                        serverCode = NetDiagnostics.reply(stage, reply)
                        reply
                    }
                    val result = flow.login(read = { kind ->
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
                        stateFlow.value = ChatScreen(Connection.Offline, error = authorizationError(result, serverCode))
                        return@runInterruptible
                    }
                    val token = checkNotNull(flow.sessionToken).encodeToByteArray()
                    try { store.save(token) } finally { token.fill(0) }
                    resetAvailable = true
                    restore(store, checkNotNull(network), checkNotNull(flow.sessionToken))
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
                                val current = stateFlow.value

                                if (current.connection == Connection.Ready) {
                                    val updated = updater.apply(
                                        current.chats,
                                        packet,
                                        ::formatChatTime
                                    )

                                    if (updated !== current.chats) {
                                        stateFlow.value = current.copy(
                                            chats = updated
                                        )

                                        NetDiagnostics.write(
                                            "CHAT_LIVE UPDATED"
                                        )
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
                stateFlow.value = ChatScreen(Connection.Offline, error = "Соединение прервано.", resetAvailable = true)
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
            stateFlow.value = ChatScreen(Connection.Offline, error = connectionError(error, problem), resetAvailable = resetAvailable)
        } catch (_: LinkageError) {
            stateFlow.value = ChatScreen(Connection.Offline, error = "Сетевой модуль недоступен.", resetAvailable = resetAvailable)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { network?.close() }
                network = null
            }
        }
    }

    suspend fun clear(): Boolean = owner.withLock {
        try {
            withContext(Dispatchers.IO) { vault().clear() }
            true
        } catch (_: Exception) {
            stateFlow.value = ChatScreen(Connection.Offline, error = "Не удалось удалить локальную сессию.", resetAvailable = true)
            false
        }
    }

    private fun open(connection: Connection): Network {
        stateFlow.value = ChatScreen(connection)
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

    private fun read(form: AuthForm): CharArray? {
        val prompt = Prompt(form)
        waiting.set(prompt)
        stateFlow.value = ChatScreen(if (network == null) Connection.Offline else Connection.Authorizing, form = form)
        var accepted: CharArray? = null
        try {
            val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3)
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

    private fun restore(store: SessionVault, active: Network, token: String) {
        stateFlow.value = ChatScreen(Connection.Restoring, resetAvailable = true)
        NetDiagnostics.write("LOGIN START")
        var code: String? = null
        val login = loginSession(active, token) { code = NetDiagnostics.reply("LOGIN", it) }
        if (login == null) {
            NetDiagnostics.write("LOGIN RESULT REJECTED")
            if (code == "client.unsupported-version") checkRelease(true)
            stateFlow.value = ChatScreen(Connection.Offline, error = "Сервер отклонил сохранённую сессию.", resetAvailable = true)
            return
        }
        NetDiagnostics.write("LOGIN RESULT OK renewed=${login.replacement != null}")
        login.replacement?.encodeToByteArray()?.let { replacement ->
            try { store.save(replacement) } finally { replacement.fill(0) }
        }
        stateFlow.value = ChatScreen(Connection.Syncing, resetAvailable = true)
        val profile = login.body.fields["profile"] as? Value.Object
        val contact = profile?.fields?.get("contact") as? Value.Object

        ownUserId = contact?.fields?.get("id").chatNumericId()

        val snapshot = ChatSync.complete(active, login.body, NetDiagnostics::write)
        if (snapshot.state != ChatFieldState.PRESENT) {
            stateFlow.value = ChatScreen(Connection.Offline, error = "Не удалось загрузить список чатов.", resetAvailable = true)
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
                lastMessageId = it.lastMessageId?.toString()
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
        stateFlow.value = ChatScreen(Connection.Ready, chats, resetAvailable = true)
    }
}

internal class ChatsViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = testRepository ?: run {
        val versionProvider = AndroidVersionProvider(application)
        ChatRepository(
            checkRelease = { force -> versionProvider.check(force) },
            vault = { AndroidSessionStore(application) },
            createNetwork = {
                NetDiagnostics.write("CLIENT profile=ANDROID appVersion=${MicaApplication.VERSION} buildNumber=${MicaApplication.BUILD}")
                KolibriTransport.network(true, installationProfile(application), report = NetDiagnostics::write)
            }
        )
    }
    val state = repository.state
    private var work: Job? = null

    fun start(retry: Boolean = false) {
        if (work?.isActive == true) return
        work = viewModelScope.launch { repository.run(retry) }
    }

    fun stop() { work?.cancel() }

    fun retry() {
        val previous = work
        previous?.cancel()
        work = viewModelScope.launch {
            previous?.join()
            repository.run(retry = true)
        }
    }

    fun reset() {
        val previous = work
        previous?.cancel()
        work = viewModelScope.launch {
            previous?.join()
            if (repository.clear()) {
                withContext(Dispatchers.IO) {
                    AvatarImages.clear(getApplication<Application>())
                    LocalChatPins.clear(getApplication<Application>())
                }
                repository.run()
            }
        }
    }

    fun submit(form: AuthForm, value: String) = repository.submit(form, value)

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
    return DeviceProfile(installationId = device, instanceId = instance, mobileClientType = "ANDROID",
        appVersion = MicaApplication.VERSION, buildNumber = MicaApplication.BUILD)
}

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
        causes.any { it is java.security.GeneralSecurityException } -> "Не удалось открыть защищённое хранилище."
        else -> "Нет соединения или произошла ошибка сеанса."
    }
}

internal fun List<Chat>.matching(query: String): List<Chat> =
    filter { it.title.contains(query.trim(), ignoreCase = true) }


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
