package mica.android

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import mica.network.*
import mica.protocol.*

internal class MessageActionsScenario(private val test: Instrumentation) {
    private val ui get() = test.uiAutomation
    private val context get() = test.targetContext
    private val wire = ActionsWire()

    fun run(extended: Boolean = false, workspace: Boolean = false) {
        wire.workspace = workspace
        val pins = if (workspace) LocalChatPins.read(context) else null
        val result = Bundle()
        var activity: Activity? = null
        var completed = false
        try {
            if (pins != null) LocalChatPins.save(context, pins.filterNot { it.toIntOrNull() in 1..180 })
            ChatsViewModel.testRepository = ChatRepository({ object : SessionVault {
                override fun load() = "fixture-D".encodeToByteArray()
                override fun save(token: ByteArray) = Unit
                override fun clear() = Unit
            } }) { Network(wire, ProtocolLog {}, MaxMobileContract(DeviceProfile())) }
            activity = test.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (workspace) {
                verifyWorkspace()
                completed = true
            } else {
                click("Тест переписки Mimp")
                waitFor("Меню переписки")
                test.waitForIdleSync()
                waitFor("MICA_TEST_D original")
                if (extended) {
                    verifyTools()
                    completed = true
                } else {
                    click("Копировать код")
                    test.runOnMainSync {
                        val contents = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                        check(contents?.getItemAt(0)?.text?.toString() == sampleCode) { "Code clipboard mismatch" }
                    }
                    report("code copied with whitespace and line breaks")
                    longPress("MICA_TEST_D incoming")
                    click("Реакция 🔥")
                    waitFor("🔥 1")
                    check(wire.requests.any { it.opcode == 178 })
                    wire.emitReactions()
                    waitFor("🔥 2")
                    click("🔥 2")
                    waitUntil("reaction removed") { wire.requests.any { it.opcode == 179 } }
                    waitFor("🔥 1")
                    capture("reactions")
                    report("reaction send, notification and removal")
                    enter("Черновик")
                    click("Эмодзи и стикеры")
                    click("Стикеры")
                    waitFor("Мои стикеры")
                    click("Мои стикеры")
                    click("Стикер #42")
                    click("Отправить стикер")
                    waitUntil("sticker request") {
                        wire.requests.any { it.opcode == 64 &&
                            (it.body.fields()["message"].fields()["attaches"] as? Value.Array)?.values?.firstOrNull()
                                .fields()["stickerId"] == Value.Integer(42.toBigInteger()) }
                    }
                    waitAbsent("Отправить стикер")
                    waitFor("Стикер #42")
                    waitUntil("sticker kept draft") { nodes().any { it.isEditable && it.text?.toString() == "Черновик" } }
                    report("sticker catalog, send and draft")
                    enter("")
                    longPress("MICA_TEST_D original")
                    for (label in listOf("Ответить", "Копировать", "Переслать", "Изменить", "Удалить", "Выбрать")) waitFor(label)
                    capture("menu")
                    click("Ответить")
                    waitFor("Ответ • Вы")
                    capture("reply")
                    enter("MICA_TEST_D reply")
                    click("Отправить сообщение")
                    waitUntil("reply request") {
                        wire.requests.any { it.opcode == 64 &&
                            ((it.body.fields()["message"].fields()["link"]).fields()["type"] as? Value.Text)?.value == "REPLY" }
                    }
                    waitFor("MICA_TEST_D reply")
                    waitAbsent("Ответ • Вы")
                    report("context actions, reply mode and acknowledged reply")

                    enter("MICA_TEST_D saved draft")
                    longPress("MICA_TEST_D original")
                    click("Изменить")
                    waitFor("Редактирование")
                    capture("edit")
                    click("Отмена")
                    waitUntil("saved draft") { nodes().any { it.isEditable && it.text?.toString() == "MICA_TEST_D saved draft" } }
                    longPress("MICA_TEST_D original")
                    click("Изменить")
                    enter("MICA_TEST_D edited")
                    click("Отправить сообщение")
                    waitFor("MICA_TEST_D edited")
                    waitUntil("edit mark") { nodes().any { it.text?.toString()?.startsWith("изменено") == true } }
                    waitUntil("draft restored after edit") { nodes().any { it.isEditable && it.text?.toString() == "MICA_TEST_D saved draft" } }
                    report("edit mode, cancel, preserved draft and acknowledged edit")

                    longPress("MICA_TEST_D edited")
                    click("Выбрать")
                    waitFor("1")
                    waitAbsent("Действия с сообщением")
                    test.waitForIdleSync()
                    SystemClock.sleep(420)
                    click("MICA_TEST_D incoming")
                    waitUntil("selection count 2") { nodes().any { it.text?.toString() == "2" } }
                    capture("selection")
                    click("Переслать")
                    waitFor("Переслать в чат")
                    capture("forward")
                    click("Избранное")
                    click("Переслать")
                    waitUntil("2 forwarded requests") {
                        wire.requests.count { it.opcode == 64 &&
                            (it.body.fields()["message"].fields()["link"].fields()["type"] as? Value.Text)?.value == "FORWARD" } == 2
                    }
                    report("two selected messages, destination picker and forwarded source references")

                    longPress("MICA_TEST_D edited")
                    click("Удалить")
                    click("Удалить у всех")
                    waitUntil("delete confirmed") { wire.requests.any { it.opcode == 66 } }
                    waitFor("Сообщение удалено")
                    wire.emitOldOriginal()
                    SystemClock.sleep(400)
                    waitAbsent("MICA_TEST_D original")
                    report("delete confirmation and rejection of stale original event")
                    completed = true
                }
            }
        } catch (error: Throwable) {
            result.putString("stream", "\nFAIL ${error.message} at ${error.stackTrace.firstOrNull()}\n")
            runCatching { capture("failure") }
        } finally {
            activity?.let { test.runOnMainSync { it.finish() } }
            if (pins != null) LocalChatPins.save(context, pins)
            ChatsViewModel.testRepository = null
        }
        if (completed) result.putString("stream", "\nPASS isolated message management\n")
        test.finish(if (completed) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun verifyWorkspace() {
        val title = "Мария Лебедева"
        waitFor(title)
        waitAbsent("Создать чат")
        test.waitForIdleSync()
        SystemClock.sleep(500)
        val row = bounds(waitFor("Дизайн продукта"))
        shell("input swipe ${row.right * 4 / 5} ${row.centerY()} ${row.left + 24} ${row.centerY()} 320")
        waitUntil("swipe to pin") { LocalChatPins.read(context).firstOrNull() == "3" }
        waitFor("Избранное")
        test.waitForIdleSync()
        SystemClock.sleep(800)
        longPress("Избранное")
        click("Закрепить")
        waitUntil("pin from selection") { LocalChatPins.read(context).take(2) == listOf("2", "3") }
        waitFor("Переместить закреплённый чат")
        capture("chats")
        test.waitForIdleSync()
        SystemClock.sleep(500)
        longPress("Дизайн продукта")
        waitFor("Снять выделение")
        capture("pin-action")
        click("Открепить")
        waitUntil("unpin") { "3" !in LocalChatPins.read(context) }
        report("chat swipe, toolbar selection, pin order and unpin")
        enter("лебед")
        waitFor(title)
        waitAbsent("Дизайн продукта")
        click("Очистить поиск")
        waitFor("Дизайн продукта")
        click("Меню")
        waitFor("Настройки")
        waitFor("Отчёты о прочтении")
        capture("settings")
        click("Назад")
        click(title)
        waitFor("Меню переписки")
        waitFor("Уже отправила в общий чат.")
        waitFor("Копировать код")
        waitAbsent("Поиск по чатам")
        test.waitForIdleSync()
        SystemClock.sleep(650)
        capture("conversation")
        longPress("Какой командой запустить сборку?")
        waitFor("Ответить")
        capture("actions")
        click("Закрыть")
        waitFor("Отправить сообщение")
        test.waitForIdleSync()
        SystemClock.sleep(300)
        val line = bounds(waitFor("Какой командой запустить сборку?"))
        shell("input swipe ${line.left + 20} ${line.centerY()} ${line.right} ${line.centerY()} 320")
        waitFor("Отмена")
        click("Отмена")
        waitAbsent("Отмена")
        val screen = bounds(checkNotNull(ui.rootInActiveWindow))
        repeat(3) {
            shell("input swipe ${screen.centerX()} ${screen.height() / 4} ${screen.centerX()} ${screen.height() * 3 / 4} 350")
        }
        click("К последнему сообщению")
        waitFor("Уже отправила в общий чат.")
        click("Назад")
        waitFor("Поиск по чатам")
        report("search, settings, long history, message actions, swipe reply, scroll to latest and back")
    }

    private fun verifyTools() {
        longPress("MICA_TEST_D incoming")
        click("Закрепить")
        click("Закрепить без уведомления")
        waitFor("Закреплено · MICA_TEST_D incoming")
        click("Открепить сообщение")
        click("Открепить")
        waitAbsent("Закреплено · MICA_TEST_D incoming")
        check(wire.requests.count { it.opcode == 55 } == 2)
        report("pin and unpin")
        click("Меню переписки")
        click("Поиск сообщений")
        waitFor("Поиск в переписке")
        enter("incoming")
        waitUntil("query entered") { nodes().any { it.isEditable && it.text?.toString() == "incoming" } }
        click("Искать во всей истории")
        waitFor("Найдено на сервере")
        capture("search")
        click("Закрыть окно")
        waitFor("MICA_TEST_D original")
        report("local and server search")
        enter("hello code")
        waitUntil("typed code") { nodes().any { it.isEditable && it.text?.toString() == "hello code" } }
        val field = nodes().first { it.isEditable }
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 6)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 10)
        }))
        click("Код")
        capture("format")
        longPress("Отправить сообщение")
        click("Без звука")
        click("Отправить сейчас")
        waitUntil("silent formatted message") {
            wire.requests.any { it.opcode == 64 && it.body.fields()["notify"] == Value.Bool(false) &&
                MessageFeatures.parse(it.body.fields()["message"].fields()).marks == listOf(TextMark("MONOSPACED", 6, 4)) }
        }
        waitFor("hello code")
        report("formatted selection and silent delivery")
        click("Меню переписки")
        click("Создать опрос")
        waitFor("Отправить опрос")
        for ((index, value) in listOf("Встреча?", "Пн", "Вт").withIndex()) {
            val input = nodes().filter { it.isEditable }[index]
            check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }))
            SystemClock.sleep(180)
        }
        click("Отправить опрос")
        waitAbsent("Отправить опрос")
        waitFor("Опрос · Голосов: 0")
        SystemClock.sleep(650)
        click("Пн")
        click("Проголосовать")
        waitUntil("poll vote") { wire.requests.any { it.opcode == 304 } }
        waitFor("Опрос · Голосов: 1")
        capture("poll")
        report("create poll and vote")
    }

    private fun report(message: String) {
        test.sendStatus(0, Bundle().apply { putString("stream", "\nPASS $message\n") })
    }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun nodes(): List<AccessibilityNodeInfo> = buildList {
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (node.isVisibleToUser) add(node)
            repeat(node.childCount) { visit(node.getChild(it)) }
        }
        visit(ui.rootInActiveWindow)
    }
    private fun node(label: String) = nodes().firstOrNull {
        it.text?.toString().equals(label, true) || it.contentDescription?.toString().equals(label, true)
    }
    private fun waitFor(label: String): AccessibilityNodeInfo {
        var match: AccessibilityNodeInfo? = null
        waitUntil(label) {
            match = node(label)
            match != null
        }
        return checkNotNull(match) { "Missing node $label" }
    }
    private fun waitAbsent(label: String) = waitUntil("absence of $label") { node(label) == null }
    private fun waitUntil(label: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < end) {
            if (condition()) return
            SystemClock.sleep(90)
        }
        error("Missing UI or request: $label")
    }
    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
    }
    private fun click(label: String) {
        waitUntil("click $label") {
            var target = node(label)
            while (target != null && !target.isClickable) target = target.parent
            target != null && target.isEnabled && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }
    private fun longPress(label: String) {
        waitFor(label)
        test.waitForIdleSync()
        SystemClock.sleep(220)
        val match = waitFor(label)
        if (!wire.workspace || label == "Избранное" || label == "Дизайн продукта") {
            var target: AccessibilityNodeInfo? = match
            while (target != null && !target.isLongClickable) target = target.parent
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return
        }
        val rect = bounds(match)
        val x = rect.centerX()
        val y = rect.centerY()
        shell("input swipe $x $y $x $y 760")
    }
    private fun enter(text: String) {
        waitUntil("editable composer") { nodes().any { it.isEditable } }
        val input = nodes().first { it.isEditable }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
    }
    private fun capture(name: String) {
        SystemClock.sleep(350)
        val screenshot = checkNotNull(ui.takeScreenshot())
        File(context.cacheDir, "mica-d-$name.png").outputStream().use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screenshot.recycle()
    }
}

private fun Value?.fields() = (this as? Value.Object)?.fields.orEmpty()

private const val sampleCode = "  hello()\n\tworld()\n"

private class ActionsWire : WireTransport {
    var workspace = false
    private fun sampleChats(): List<Value> {
        val samples = listOf(
            "Мария Лебедева" to "Уже отправила в общий чат.",
            "Избранное" to "Список задач на завтра",
            "Дизайн продукта" to "Кирилл: Поменял отступы в макете",
            "Алексей" to "Увидимся в субботу!",
            "Книжный клуб" to "Встречаемся в семь у входа",
            "Аня Петрова" to "Аудио на сорок минут не пугайся 😅",
            "Рабочая группа" to "Никита: Проверил на планшете",
            "Лиза" to "Скинь адрес, пожалуйста",
            "Рома Соколов" to "Спасибо за помощь!",
            "Семья" to "Будем через десять минут",
            "Настя" to "Кажется, я нашла то самое место"
        )
        return List(180) { i ->
            val (name, preview) = samples.getOrNull(i) ?: ("Архив ${i + 1}" to "Тестовая переписка")
            val id = i + 1L
            val time = num(now - i * 2_100_000L)
            Value.Object(mapOf(
                "id" to num(id), "type" to Value.Text(if (i in listOf(2, 4, 6, 9)) "CHAT" else "DIALOG"),
                "title" to Value.Text(name), "lastEventTime" to time,
                "newMessages" to num(when (i) { 2 -> 6; 4 -> 12; 7 -> 1; else -> 0 }),
                "lastMessage" to LocalContract.fields("id" to num(80), "time" to time, "text" to Value.Text(preview))
            ) + if (i == 1) mapOf("participants" to LocalContract.fields("7" to num(1))) else emptyMap())
        }
    }

    private fun sampleMessages(): List<Value> {
        val code = "./gradlew assembleDebug"
        return List(64) { msg(it + 1L, "Обсуждение проекта · ${it + 1}", if (it % 2 == 0) 7 else 8) } + listOf(
            msg(65, "Кстати, я закончила с иконками.", 8),
            msg(66, "Пришлёшь сегодня?", 7),
            msg(67, "Они уже в общей папке.", 8),
            msg(68, "Сейчас посмотрю.", 7),
            msg(69, "Нашёл, спасибо!", 7),
            msg(70, "А у тебя как дела с приложением?", 8),
            msg(71, "Только что собрал. Поменял форму сообщений и отступы.", 7),
            msg(72, "Уже можно проверить на телефоне.", 7),
            msg(73, "Как тебе новая версия?", 7),
            msg(74, "Удобнее. В списке теперь видно больше чатов, а текст всё ещё хорошо читается.", 8),
            msg(75, "Проверишь ещё на маленьком экране?", 7),
            msg(76, "Да, как раз есть такой под рукой.", 8),
            msg(77, "Какой командой запустить сборку?", 8),
            msg(78, code, 7, 1, "elements" to MessageFeatures.elements(code, listOf(TextMark("MONOSPACED", 0, code.length))),
                "reactionInfo" to LocalContract.fields("counters" to Value.Array(listOf(
                    LocalContract.fields("reaction" to Value.Text("👍"), "count" to num(1)))))),
            msg(79, "Спасибо! Пришли потом скриншот.", 7),
            msg(80, "Уже отправила в общий чат.", 8)
        )
    }
    val requests = CopyOnWriteArrayList<Packet>()
    private lateinit var listener: TransportListener
    private var nextId = 20L
    private val now = System.currentTimeMillis() - 10_000
    private fun num(value: Long) = Value.Integer(value.toBigInteger())
    private fun msg(id: Long, text: String, sender: Long, chat: Long = 1L, vararg extra: Pair<String, Value>) =
        Value.Object(mapOf("id" to num(id), "chatId" to num(chat), "sender" to num(sender),
            "time" to num(now + id), "text" to Value.Text(text)) + mapOf(*extra))
    override fun connect(listener: TransportListener) { this.listener = listener }
    override fun send(bytes: ByteArray): CompletableFuture<Unit> {
        val packet = PacketCodec.decode(bytes)
        requests += packet
        val payload = packet.body.fields()
        val body = when (packet.opcode) {
            19 -> LocalContract.fields(
                "profile" to LocalContract.fields("contact" to LocalContract.fields("id" to num(7))),
                "chats" to Value.Array(if (workspace) sampleChats() else listOf(
                    LocalContract.fields("id" to num(1), "type" to Value.Text("DIALOG"),
                        "title" to Value.Text("Тест переписки Mimp"), "lastEventTime" to num(now)),
                    LocalContract.fields("id" to num(2), "type" to Value.Text("DIALOG"),
                        "participants" to LocalContract.fields("7" to num(1)))
                ))
            )
            49 -> LocalContract.fields("messages" to Value.Array(if (workspace) sampleMessages() else listOf(
                msg(9, "🧑‍💻 " + sampleCode, 8, 1, "elements" to MessageFeatures.elements("🧑‍💻 " + sampleCode,
                    listOf(TextMark("MONOSPACED", "🧑‍💻 ".length, sampleCode.length)))),
                msg(10, "MICA_TEST_D original", 7), msg(11, "MICA_TEST_D incoming", 8)
            )))
            73 -> LocalContract.fields("result" to Value.Array(listOf(msg(14, "Найдено на сервере", 8))))
            304 -> LocalContract.fields("state" to LocalContract.fields("total" to num(1), "result" to Value.Array(listOf(
                LocalContract.fields("answerId" to num(1), "voteCount" to num(1), "options" to num(1))))))
            27 -> LocalContract.fields("sections" to Value.Array(listOf(LocalContract.fields(
                "id" to Value.Text("NEW_STICKER_SETS"), "stickerSets" to Value.Array(listOf(num(9)))))))
            28 -> if (payload["type"] == Value.Text("STICKER_SET")) {
                LocalContract.fields("stickerSets" to Value.Array(listOf(LocalContract.fields("id" to num(9),
                    "name" to Value.Text("Мои стикеры"), "stickers" to Value.Array(listOf(num(42)))))))
            } else LocalContract.fields("stickers" to Value.Array(listOf(LocalContract.fields("id" to num(42)))))
            178, 179 -> LocalContract.fields("reactionInfo" to LocalContract.fields(
                "counters" to Value.Array(listOf(LocalContract.fields("reaction" to Value.Text("🔥"), "count" to num(1)))),
                "yourReaction" to if (packet.opcode == 178) Value.Text("🔥") else Value.Nil))
            64 -> {
                val message = payload["message"].fields()
                val link = message["link"] ?: Value.Nil
                val chat = (payload["chatId"] as Value.Integer).value.toLong()
                val first = (message["attaches"] as? Value.Array)?.values?.firstOrNull().fields()
                val extras = if (first["_type"] == Value.Text("POLL")) Value.Array(listOf(LocalContract.fields(
                    "_type" to Value.Text("POLL"), "pollId" to num(33), "title" to Value.Text("Встреча?"),
                    "answers" to Value.Array(listOf(LocalContract.fields("answerId" to num(1), "text" to Value.Text("Пн")),
                        LocalContract.fields("answerId" to num(2), "text" to Value.Text("Вт"))))
                ))) else message["attaches"] ?: Value.Array(emptyList())
                LocalContract.fields("message" to msg(nextId++,
                    (message["text"] as? Value.Text)?.value ?: "MICA_TEST_D forwarded", 7, chat,
                    "cid" to checkNotNull(message["cid"]), "link" to link, "attaches" to extras))
            }
            67 -> LocalContract.fields("message" to msg(10,
                (payload["text"] as Value.Text).value, 7, 1,
                "status" to Value.Text("EDITED"), "updateTime" to num(now + 50)))
            else -> LocalContract.fields()
        }
        listener.binary(PacketCodec.encode(packet.copy(command = 1, body = body)))
        return CompletableFuture.completedFuture(Unit)
    }
    fun emitReactions() {
        listener.binary(PacketCodec.encode(Packet(10, 0, 0, 155, LocalContract.fields(
            "chatId" to num(1), "messageId" to num(11), "counters" to Value.Array(listOf(
                LocalContract.fields("reaction" to Value.Text("🔥"), "count" to num(2))))))))
    }
    fun emitOldOriginal() {
        listener.binary(PacketCodec.encode(Packet(11, 0, 0, 128,
            LocalContract.fields("chatId" to num(1), "message" to msg(10, "MICA_TEST_D original", 7)))))
    }
    override fun ping(): CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    override fun abort(problem: NetworkProblem) = Unit
    override fun close() = Unit
}
