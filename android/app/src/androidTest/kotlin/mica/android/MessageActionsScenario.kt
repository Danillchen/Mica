package mica.android

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mica.network.*
import mica.protocol.*

internal class MessageActionsScenario(private val test: Instrumentation) {
    private val ui get() = test.uiAutomation
    private val context get() = test.targetContext
    private val wire = ActionsWire()

    fun run(extended: Boolean = false, workspace: Boolean = false, profiles: Boolean = false,
            interactive: Boolean = false, viewerOnly: Boolean = false, mediaFlow: Boolean = false) {
        wire.workspace = workspace
        var leaveOpen = false
        val pins = if (workspace) LocalChatPins.read(context) else null
        val result = Bundle()
        val activity = AtomicReference<Activity?>()
        var completed = false
        try {
            if (pins != null) LocalChatPins.save(context, pins.filterNot { it.toIntOrNull() in 1..180 })
            ChatsViewModel.testRepository = ChatRepository({ object : SessionVault {
                override fun load() = "fixture-D".encodeToByteArray()
                override fun save(token: ByteArray) = Unit
                override fun clear() = Unit
            } }) { Network(wire, ProtocolLog {}, MaxMobileContract(DeviceProfile())) }
            val opened = test.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            activity.set(opened)
            if (mediaFlow) {
                verifyChatMedia()
                verifyPlayingVideo(opened as MainActivity)
                completed = true
            } else if (viewerOnly) {
                verifyPhotoViewerDrag(opened as MainActivity)
                completed = true
            } else if (profiles) {
                verifyProfiles(opened, measure = !interactive)
                if (interactive) { leaveOpen = true; return }
                completed = true
            } else if (workspace) {
                verifyWorkspace()
                completed = true
            } else {
                click("Тест переписки Mimp")
                waitFor("Меню переписки")
                test.waitForIdleSync()
                waitFor("MICA_TEST_D original")
                if (extended) {
                    verifyTools(activity)
                    completed = true
                } else {
                    verifyExplicitOlderHistory(opened)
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
                    wire.deferReactionRemoval = true
                    click("🔥 2")
                    waitUntil("reaction removal admitted and awaiting synthetic acknowledgement") { wire.reactionRemovalPending }
                    try {
                        waitFor("🔥 2")
                        longPress("MICA_TEST_D incoming")
                        waitUntil("same-message reaction is disabled with the pending reason") {
                            nodes().any { it.text?.toString()?.contains("Реакция отправляется…") == true } &&
                                clickableNode("Реакция ❤️")?.isEnabled == false
                        }
                        waitUntil("reaction details remain available") { clickableNode("Кто отреагировал")?.isEnabled == true }
                        click("Закрыть")
                        longPress("MICA_TEST_D original")
                        waitUntil("another message retains usable reaction controls") { clickableNode("Реакция ❤️")?.isEnabled == true }
                        click("Закрыть")
                    } finally {
                        wire.releaseReactionRemoval()
                    }
                    waitFor("🔥 1")
                    longPress("MICA_TEST_D incoming")
                    waitUntil("reaction control usable after acknowledgement") { clickableNode("Реакция ❤️")?.isEnabled == true }
                    click("Закрыть")
                    check(wire.requests.count { it.opcode == 178 } == 1 && wire.requests.count { it.opcode == 179 } == 1)
                    capture("reactions")
                    report("reaction send, notification and removal with scoped pending controls")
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
                    verifyComposerEmoji()
                    enter("")
                    longPress("MICA_TEST_D original")
                    for (label in listOf("Ответить", "Копировать", "Переслать", "Изменить", "Удалить", "Выбрать")) waitFor(label)
                    capture("menu")
                    click("Ответить")
                    waitFor("Ответ • Вы")
                    waitFor("Отменить ответ")
                    waitUntil("reply banner jumps to its original message") {
                        nodes().firstOrNull { row ->
                            row.actionList.any {
                                it.id == AccessibilityNodeInfo.ACTION_CLICK &&
                                    it.label?.toString() == "Перейти к исходному сообщению"
                            }
                        }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        waitUntil("jump highlights the original message") {
                            nodes().any { it.stateDescription?.toString() == "Сообщение после перехода" }
                        }
                    }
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

                    val savedDraft = "MICA_TEST_D saved draft"
                    val cursor = 8
                    enter(savedDraft)
                    waitUntil("normal draft entered") {
                        nodes().any { it.isEditable && it.text?.toString() == savedDraft }
                    }
                    val draftField = nodes().first { it.isEditable && it.text?.toString() == savedDraft }
                    check(draftField.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
                    }))
                    fun waitForDraftCursor(step: String) = waitUntil(step) {
                        nodes().any {
                            it.isEditable && it.text?.toString() == savedDraft &&
                                it.textSelectionStart == cursor && it.textSelectionEnd == cursor
                        }
                    }
                    waitForDraftCursor("normal draft cursor set")
                    longPress("MICA_TEST_D original")
                    click("Изменить")
                    waitFor("Редактирование")
                    waitFor("Сохранить изменения")
                    capture("edit")
                    enter("discard this edit")
                    click("Отменить редактирование")
                    waitForDraftCursor("draft and cursor restored after canceled edit")
                    longPress("MICA_TEST_D original")
                    click("Изменить")
                    waitUntil("canceled edit text is not restored") {
                        nodes().any { it.isEditable && it.text?.toString() == "MICA_TEST_D original" }
                    }
                    enter("MICA_TEST_D edited")
                    click("Сохранить изменения")
                    waitFor("MICA_TEST_D edited")
                    waitUntil("edit mark") { nodes().any { it.text?.toString()?.startsWith("изменено") == true } }
                    waitForDraftCursor("draft and cursor restored after completed edit")
                    report("edit mode, cancel, preserved draft and cursor, and acknowledged edit")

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
                    val repository = checkNotNull(ChatsViewModel.testRepository)
                    val epoch = repository.state.value.sessionEpoch
                    // Absence alone would also pass if the fixture disconnected instead of delivering the event.
                    val stale = runBlocking {
                        withTimeoutOrNull(12_000) {
                            repository.conversationEvents.onSubscription { wire.emitOldOriginal() }.first {
                                it.chatId == "1" && it.message.id == "10" && it.message.text == "MICA_TEST_D original"
                            }
                        }
                    }
                    check(stale != null) { "Stale original event did not reach the conversation repository" }
                    test.waitForIdleSync()
                    check(repository.state.value.let { it.connection == Connection.Ready && it.sessionEpoch == epoch }) {
                        "Stale original event replaced or disconnected the test session"
                    }
                    waitAbsent("MICA_TEST_D original")
                    report("delete confirmation and rejection of stale original event")
                    verifyRemovedSelectionDoesNotConsumeBack(opened)
                    verifyFailedPhotoTapSelectsMessage()
                    verifyPhotoViewerDrag(opened as MainActivity)
                    completed = true
                }
            }
        } catch (error: Throwable) {
            result.putString("stream", "\nFAIL ${error.message} at ${error.stackTrace.firstOrNull()}\n")
            runCatching { capture("failure") }
        } finally {
            if (!leaveOpen) activity.get()?.let { test.runOnMainSync { it.finish() } }
            if (pins != null) LocalChatPins.save(context, pins)
            if (!leaveOpen) ChatsViewModel.testRepository = null
        }
        if (completed) result.putString("stream", "\nPASS isolated message management\n")
        test.finish(if (completed) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun verifyProfiles(activity: Activity, measure: Boolean) {
        val chat = "Дизайн продукта"
        click(chat)
        waitFor("Аватар · Лена Морозова")
        waitFor("Кирилл Сергеев")
        waitFor("Аватар · Кирилл Сергеев")
        waitFor("Воспроизвести голосовое")
        if (android.os.Build.VERSION.SDK_INT >= 29) waitFor("Записать голосовое")
        waitFor("🔥 2")
        waitFor("👍 1")
        check(wire.requests.any { it.opcode == 180 })
        check(wire.requests.count { it.opcode == 32 } == 1)
        capture("group")
        click("Назад")
        waitFor("Поиск по чатам")
        waitAbsent("Успеваем к пятнице?")
        wire.deferGroupHistory = true
        click(chat)
        waitUntil("request sent") { wire.delayedHistory != null }
        val last = "Успеваем к пятнице?"
        waitFor(last)
        test.waitForIdleSync()
        SystemClock.sleep(350)
        val before = bounds(waitFor(last))
        wire.releaseHistory()
        test.waitForIdleSync()
        SystemClock.sleep(450)
        val after = bounds(waitFor(last))
        check(before == after) { "Latest message shifted on refresh: $before -> $after" }
        check(wire.requests.count { it.opcode == 32 } == 1)
        report("group author names, avatar slots, voice control, cached profiles and stable preview before refresh")
        if (measure) scrollGroup(activity)
    }

    private fun scrollGroup(activity: Activity) {
        val screen = bounds(checkNotNull(ui.rootInActiveWindow))
        val frames = CopyOnWriteArrayList<Long>()
        val starts = CopyOnWriteArrayList<Long>()
        val steps = listOf(FrameMetrics.UNKNOWN_DELAY_DURATION, FrameMetrics.INPUT_HANDLING_DURATION,
            FrameMetrics.ANIMATION_DURATION, FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION,
            FrameMetrics.SYNC_DURATION, FrameMetrics.COMMAND_ISSUE_DURATION, FrameMetrics.SWAP_BUFFERS_DURATION)
        val sums = LongArray(steps.size)
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (duration > 0) {
                frames.add(duration / 1_000_000)
                starts.add(metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP))
                steps.forEachIndexed { i, step -> sums[i] += metrics.getMetric(step) }
            }
        }
        test.runOnMainSync {
            activity.window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        }
        try {
            repeat(3) {
                shell("input swipe " + screen.centerX() + " " + screen.height()/4 + " " +
                    screen.centerX() + " " + screen.height()*3/4 + " 550")
            }
            waitFor("К последнему сообщению")
        } finally {
            test.runOnMainSync { activity.window.removeOnFrameMetricsAvailableListener(listener) }
        }
        val intervals = starts.zipWithNext { left, right -> (right - left) / 1_000_000 }.sorted()
        if (intervals.isNotEmpty()) report("frame intervals p50=" + intervals[intervals.size / 2] +
            "ms p95=" + intervals[intervals.size * 95 / 100] + "ms")
        val times = frames.sorted()
        if (times.isNotEmpty()) report("scroll frames=" + times.size + " p50=" + times[times.size/2] +
            "ms p95=" + times[times.size*95/100] + "ms over50=" + times.count { it > 50 } +
            " avgMs(delay/input/anim/layout/draw/sync/issue/swap)=" +
            sums.joinToString("/") { (it / times.size / 1_000_000).toString() })
        click("К последнему сообщению")
        waitFor("Успеваем к пятнице?")
        waitAbsent("К последнему сообщению")
        report("group scroll and return to latest")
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
        performChatAction("Дизайн продукта", "Переместить чат выше")
        waitUntil("accessible pin moved up") { LocalChatPins.read(context).take(2) == listOf("3", "2") }
        performChatAction("Дизайн продукта", "Переместить чат ниже")
        waitUntil("accessible pin moved down") { LocalChatPins.read(context).take(2) == listOf("2", "3") }
        capture("chats")
        test.waitForIdleSync()
        SystemClock.sleep(500)
        longPress("Дизайн продукта")
        waitFor("Снять выделение")
        capture("pin-action")
        click("Открепить")
        waitUntil("unpin") { "3" !in LocalChatPins.read(context) }
        report("chat swipe, toolbar selection, accessible pin reorder and unpin")
        enter("лебед")
        waitFor(title)
        waitAbsent("Дизайн продукта")
        click("Очистить поиск")
        waitFor("Дизайн продукта")
        click("Меню")
        waitFor("Настройки")
        waitFor("Отчёты о прочтении")
        capture("settings")
        repeat(3) {
            if (node("Проверить обновления") == null) {
                nodes().firstOrNull { it.isScrollable &&
                    it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } }
                    ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                test.waitForIdleSync()
                SystemClock.sleep(300)
            }
        }
        check(waitFor("Проверить обновления").isEnabled)
        report("Settings exposes the manual app-update check without starting it")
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
        waitFor(if (android.os.Build.VERSION.SDK_INT >= 29) "Записать голосовое" else "Отправить сообщение")
        test.waitForIdleSync()
        SystemClock.sleep(300)
        val line = bounds(waitFor("Какой командой запустить сборку?"))
        shell("input swipe ${line.left + 20} ${line.centerY()} ${line.right} ${line.centerY()} 320")
        waitFor("Отменить ответ")
        click("Отменить ответ")
        waitAbsent("Отменить ответ")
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

    private fun verifyTools(activity: AtomicReference<Activity?>) {
        longPress("MICA_TEST_D incoming")
        click("Закрепить")
        click("Закрепить без уведомления")
        waitFor("Закреплено · MICA_TEST_D incoming")
        click("Открепить сообщение")
        click("Открепить")
        waitAbsent("Закреплено · MICA_TEST_D incoming")
        check(wire.requests.count { it.opcode == 55 } == 2)
        report("pin and unpin")
        verifyLocalSearchRecreation(activity)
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
        val beforeDelivery = wire.requests.count { it.opcode == 64 }
        longPress("Отправить сообщение")
        click("Без звука")
        waitFor("✓ Без звука")
        recreateActivity(activity)
        waitFor("✓ Без звука")
        check(wire.requests.count { it.opcode == 64 } == beforeDelivery) { "Restoring delivery options sent a message" }
        click("Отправить сейчас")
        waitUntil("silent formatted message") {
            wire.requests.any { it.opcode == 64 && it.body.fields()["notify"] == Value.Bool(false) &&
                MessageFeatures.parse(it.body.fields()["message"].fields()).marks == listOf(TextMark("MONOSPACED", 6, 4)) }
        }
        waitFor("hello code")
        report("formatted selection, silent delivery options restored without sending, and explicit send")
        click("Меню переписки")
        click("Создать опрос")
        waitFor("Отправить опрос")
        val beforePoll = wire.requests.count { it.opcode == 64 }
        enterPollField("Вопрос", "Встреча?")
        enterPollField("Вариант 1", "Пн")
        enterPollField("Вариант 2", " ПН ")
        waitFor("Варианты ответа должны различаться.")
        waitUntil("poll publish disabled for duplicate options") {
            node("Отправить опрос") != null && clickableNode("Отправить опрос")?.isEnabled != true
        }
        check(wire.requests.count { it.opcode == 64 } == beforePoll)
        enterPollField("Вариант 2", "Вт")
        click("Закрыть опрос")
        waitFor("Удалить черновик?")
        click("Продолжить редактирование")
        fun hasExactPollDraft(): Boolean =
            pollField("Вопрос")?.text?.toString() == "Встреча?" &&
                pollField("Вариант 1")?.text?.toString() == "Пн" &&
                pollField("Вариант 2")?.text?.toString() == "Вт"
        waitUntil("poll draft survives cancelling dismissal", ::hasExactPollDraft)
        click("Закрыть опрос")
        click("Сохранить черновик и закрыть")
        waitAbsent("Отправить опрос")
        waitFor("Меню переписки")
        check(wire.requests.count { it.opcode == 64 } == beforePoll) { "Saving a draft sent a message" }
        click("Назад")
        waitFor("Поиск по чатам")
        waitAbsent("Меню переписки")
        click("Тест переписки Mimp")
        click("Меню переписки")
        click("Черновик опроса")
        waitUntil("saved poll question and ordered choices survive leaving and reopening the chat", ::hasExactPollDraft)
        check(wire.requests.count { it.opcode == 64 } == beforePoll) { "Reopening a draft sent a message" }
        report("saved poll draft reopens from chat with exact text and option order, without sending")
        waitUntil("poll publish enabled") { clickableNode("Отправить опрос")?.isEnabled == true }
        val publish = checkNotNull(clickableNode("Отправить опрос"))
        check(publish.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        // Target the same control again, never the chat behind a dismissed sheet.
        publish.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        waitAbsent("Отправить опрос")
        waitFor("Опрос · Голосов: 0")
        check(wire.requests.count { it.opcode == 64 } == beforePoll + 1)
        click("Пн")
        click("Проголосовать")
        waitUntil("poll vote") { wire.requests.any { it.opcode == 304 } }
        waitFor("Опрос · Голосов: 1")
        capture("poll")
        report("validate poll, keep draft on cancelled dismissal, submit once on double tap, and vote")
    }

    private fun verifyLocalSearchRecreation(activity: AtomicReference<Activity?>) {
        val field = "Поиск в переписке"
        val query = "incoming"
        val remoteSearches = wire.requests.count { it.opcode == 73 }
        fun openSearch() {
            click("Меню переписки")
            click("Поиск сообщений")
            waitFor(field)
        }
        fun searchInput(): AccessibilityNodeInfo? {
            // Search lives in its own Dialog window. A Compose label may be on a virtual
            // child of the editable node, particularly once the clear button is present.
            if (node("Поиск сообщений") == null || node("Закрыть окно") == null) return null
            return editableForLabel(field)
        }
        fun typeQuery() {
            waitUntil("editable search dialog field") { searchInput() != null }
            check(checkNotNull(searchInput()).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query)
            }))
        }
        fun waitForLocalResult(phase: String) {
            waitUntil("local search query $query: $phase") { searchInput()?.text?.toString() == query }
            waitFor("MICA_TEST_D incoming")
            // Only a cached search result has this action, not the underlying conversation row.
            waitFor("Перейти")
        }

        openSearch()
        typeQuery()
        waitForLocalResult("first entry")
        recreateActivity(activity)
        // Do not reopen search after recreation. Its window and query must be restored by the UI.
        waitFor(field)
        waitForLocalResult("restored after recreation")
        click("Закрыть окно")
        waitAbsent(field)
        openSearch()
        waitAbsent("Очистить поиск")
        waitAbsent("Перейти")
        check(clickableNode("Искать во всей истории")?.isEnabled != true) {
            "Explicitly closed search retained the previous query"
        }
        check(wire.requests.count { it.opcode == 73 } == remoteSearches) {
            "Restoring or reopening a local search requested remote history"
        }
        report("activity recreation preserves active local search, explicit close clears it, no server lookup")

        // Continue the existing explicit server-search scenario from the newly opened empty window.
        typeQuery()
        waitForLocalResult("new query after explicit close")
    }

    private fun recreateActivity(current: AtomicReference<Activity?>) {
        val previous = checkNotNull(current.get())
        val application = previous.application
        val resumed = CountDownLatch(1)
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (activity is MainActivity && activity !== previous) current.set(activity)
            }
            override fun onActivityResumed(activity: Activity) {
                if (activity === current.get() && activity !== previous) resumed.countDown()
            }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        try {
            test.runOnMainSync {
                application.registerActivityLifecycleCallbacks(callbacks)
                previous.recreate()
            }
            check(resumed.await(12, TimeUnit.SECONDS)) { "Recreated message activity did not resume" }
            test.waitForIdleSync()
        } finally {
            test.runOnMainSync { application.unregisterActivityLifecycleCallbacks(callbacks) }
        }
    }

    private fun verifyExplicitOlderHistory(activity: Activity) {
        val viewModel = java.util.concurrent.atomic.AtomicReference<ChatsViewModel>()
        test.runOnMainSync {
            viewModel.set(ViewModelProvider(activity as MainActivity)[ChatsViewModel::class.java])
        }
        fun conversation() = viewModel.get().conversation.value
        waitUntil("initial history ready for explicit load") {
            conversation()?.let { it.status == ConversationStatus.Ready && !it.refreshing && it.hasMore } == true
        }
        val before = checkNotNull(conversation())
        val loadOlder = "Загрузить более ранние сообщения"
        // This short fixture needs no touch swipe. The existing offline response repeats the loaded rows.
        click(loadOlder)
        waitUntil("explicit older-history load reaches the end") {
            conversation()?.let {
                it.chat.id == before.chat.id && it.status == ConversationStatus.Ready &&
                    !it.loadingOlder && !it.hasMore
            } == true
        }
        check(checkNotNull(conversation()).messages.map { it.id } == before.messages.map { it.id })
        waitAbsent(loadOlder)
        waitFor("MICA_TEST_D original")
        report("explicit older-history control loads without a directional swipe")
    }

    private fun verifyRemovedSelectionDoesNotConsumeBack(activity: Activity) {
        val incoming = "MICA_TEST_D incoming"
        longPress(incoming)
        click("Выбрать")
        waitFor("1")
        val model = AtomicReference<ChatsViewModel>()
        val selected = AtomicReference<String>()
        val deleteCountBefore = wire.requests.count { it.opcode == ChatMessageActions.DELETE }
        check(deleteCountBefore == 1) { "Expected exactly one earlier confirmed delete" }
        test.runOnMainSync {
            val viewModel = ViewModelProvider(activity as MainActivity)[ChatsViewModel::class.java]
            model.set(viewModel)
            val opened = checkNotNull(viewModel.conversation.value)
            val message = opened.messages
                .single { it.text == incoming && !it.removed }
            selected.set(message.id)
            // Use the fixture-backed model, not the UI confirmation that clears local selection first.
            val screen = viewModel.state.value
            val scope = checkNotNull(viewModel.renderedDeleteScope(opened, screen.localAccountId, screen.sessionEpoch))
            viewModel.deleteMessages(ConfirmedConversationDelete(scope, listOf(message.id), forEveryone = false))
        }
        waitUntil("selected message disappears while selection was active") {
            model.get().conversation.value?.messages?.none { it.id == selected.get() && !it.removed } == true
        }
        val newDeletes = wire.requests.filter { it.opcode == ChatMessageActions.DELETE }.drop(deleteCountBefore)
        val expectedBody = ChatMessageActions.deleteBody(1.toBigInteger(), listOf(selected.get().toBigInteger()), forMe = true)
        check(newDeletes.map(Packet::body) == listOf(expectedBody)) { "Expected exactly one delete-for-me of the selected incoming message" }
        waitFor("Меню переписки")
        shell("input keyevent KEYCODE_BACK")
        waitFor("Поиск по чатам")
        check(model.get().conversation.value == null)
        report("deleting a selected message does not consume Back")
    }

    private fun verifyFailedPhotoTapSelectsMessage() {
        wire.selectionPhoto = true
        click("Избранное")
        waitFor(photoSelectionAnchor)
        val retry = "Повторить загрузку"
        val failed = "Не удалось загрузить фото"
        fun AccessibilityNodeInfo.hasLabel(label: String) = label in text?.toString().orEmpty() ||
            label in contentDescription?.toString().orEmpty() || actionList.any { it.label?.toString() == label }
        waitUntil("offline photo reaches the real retry state") {
            nodes().any { it.hasLabel(retry) }
        }
        longPress(photoSelectionAnchor)
        click("Выбрать")
        waitFor("1")
        waitAbsent("Действия с сообщением")
        test.waitForIdleSync()

        var target: AccessibilityNodeInfo? = null
        waitUntil("failed photo tile remains visible in selection mode") {
            val visible = nodes()
            target = visible.firstOrNull { it.text?.toString() == retry || it.text?.toString() == failed }
                ?: visible.firstOrNull { it.hasLabel(retry) || it.hasLabel(failed) }
                ?: visible.firstOrNull { it.hasLabel("Фотография") }
            target != null
        }
        val tile = checkNotNull(target)
        val rect = bounds(tile)
        check(!rect.isEmpty)
        // Compose may merge the placeholder into its full-width selection row. Aim inside
        // the left-aligned incoming photo in that case, not in the empty half of a wide row.
        val x = if (tile.className?.toString() == "android.widget.CheckBox") {
            rect.left + minOf(rect.width() / 2, (120 * context.resources.displayMetrics.density).toInt())
        } else rect.centerX()
        // Accessibility click can climb to the row and miss the child pointer interceptor.
        shell("input tap $x ${rect.centerY()}")
        waitFor("2")
        click("Закрыть")
        waitFor("Меню переписки")
        waitUntil("photo retry returns after leaving selection") {
            nodes().any { it.hasLabel(retry) }
        }
        report("physical tap on failed photo selects the message instead of retrying")
    }

    /** Exercise the full path from a late history response and an incoming message to the viewer. */
    private fun verifyChatMedia() {
        wire.mediaFlow = true
        wire.deferGroupHistory = true
        // This cache belongs to the instrumentation process. Never add a test URL handler to the app.
        @Suppress("UNCHECKED_CAST")
        val images = AttachmentImageLoader::class.java.getDeclaredField("cache").apply { isAccessible = true }
            .get(AttachmentImageLoader) as android.util.LruCache<String, Bitmap>
        for (i in 1..3) {
            val bitmap = Bitmap.createBitmap(480, 240, Bitmap.Config.ARGB_8888)
            val brush = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(listOf(0xff455951, 0xff514a41, 0xff485161)[i - 1].toInt())
            brush.color = android.graphics.Color.WHITE
            brush.textSize = 42f
            canvas.drawText("Mimp  /  0$i", 122f, 138f, brush)
            images.put(mediaFixtureUrl(i), bitmap)
        }
        click("Тест переписки Mimp")
        waitUntil("delayed history ready") { wire.delayedHistory != null }
        waitFor("Загрузка сообщений...")
        wire.releaseHistory()
        fun openPhoto(index: Int = 0) {
            waitUntil("tappable photo $index") {
                nodes().filter { it.contentDescription?.toString() == "Фотография" && it.isClickable }
                    .sortedBy { bounds(it).top }.getOrNull(index)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            waitFor("Закрыть фото")
        }
        fun drag(from: Float, to: Float) {
            val rect = bounds(checkNotNull(ui.rootInActiveWindow))
            val x = rect.centerX()
            shell("input swipe $x ${rect.top + (rect.height() * from).toInt()} $x ${rect.top + (rect.height() * to).toInt()} 320")
        }
        openPhoto()
        waitFor("1 из 2")
        drag(.33f, .39f)
        test.waitForIdleSync()
        waitFor("Закрыть фото")
        drag(.29f, .76f)
        waitFor("Воспроизвести видео")
        report("cached album opens after delayed history, short swipe returns, long swipe closes")
        click("Воспроизвести видео")
        waitFor("Закрыть видео")
        waitFor("Не удалось воспроизвести")
        drag(.28f, .73f)
        waitAbsent("Закрыть видео")
        openPhoto(1)
        waitFor("2 из 2")
        // Only the second page has validated bytes. A stale page-0 action cannot open this picker.
        val originals = AttachmentImageLoader::class.java.getDeclaredField("completedOriginals")
            .apply { isAccessible = true }.get(AttachmentImageLoader) as CompletedPhotoOriginals
        val wasEnabled = originals.begin() != null
        originals.setEnabled(true)
        try {
            val encoded = java.io.ByteArrayOutputStream().use { out ->
                check(images.get(mediaFixtureUrl(2)).compress(Bitmap.CompressFormat.PNG, 100, out))
                out.toByteArray()
            }
            check(originals.complete(checkNotNull(originals.begin()), mediaFixtureUrl(2), encoded))
            click("Сохранить фото")
            waitUntil("system document picker for the visible album page") {
                ui.rootInActiveWindow?.packageName?.toString()?.endsWith(".documentsui") == true
            }
            waitUntil("suggested PNG name") { nodes().any { it.text?.toString()?.startsWith("Mimp-photo") == true } }
            shell("input keyevent KEYCODE_BACK")
            SystemClock.sleep(500)
            if (ui.rootInActiveWindow?.packageName?.toString()?.endsWith(".documentsui") == true)
                shell("input keyevent KEYCODE_BACK")
            waitFor("2 из 2")
            report("Save opens the document picker for page two and cancellation keeps the same viewer")
        } finally {
            originals.setEnabled(wasEnabled)
        }
        click("Закрыть фото")
        report("second photo opens after closing the video")
        wire.emitPhoto()
        waitFor("Новое фото")
        openPhoto(2)
        waitAbsent("1 из 2")
        click("Закрыть фото")
        report("new incoming photo opens without re-entering the chat")

        val boundsBefore = bounds(waitFor("Новое фото"))
        longPress("Фотография")
        waitFor("Сохранить фото")
        waitFor("Ответить")
        val root = bounds(checkNotNull(ui.rootInActiveWindow))
        val firstAction = bounds(waitFor("Ответить"))
        check(firstAction.width() < root.width() && root.contains(firstAction)) { "Menu is not a floating window" }
        click("Все реакции")
        waitFor("Свернуть реакции")
        click("Свернуть реакции")
        waitFor("Все реакции")
        shell("input keyevent KEYCODE_BACK")
        waitFor("Новое фото")
        check(bounds(waitFor("Новое фото")) == boundsBefore) { "Menu moved conversation rows" }
        longPress("Воспроизвести видео")
        waitFor("Переслать")
        shell("input tap ${root.left + 4} ${root.centerY()}")
        waitFor("Воспроизвести видео")
        waitAbsent("Закрыть видео")
        report("photo/video long press, compact actions, reaction expansion, Back and outside touch")
    }

    /** Use the real Android decoder and texture output. Only the media source is local to the test APK. */
    private fun verifyPlayingVideo(activity: MainActivity) {
        val rendering = CountDownLatch(1)
        val closed = "MICA_TEST_D video closed"
        test.runOnMainSync {
            val state = checkNotNull(ViewModelProvider(activity)[ChatsViewModel::class.java].conversation.value)
            val video = state.messages.flatMap { it.attachments }.filterIsInstance<ChatAttachment.Video>().first()
            activity.setContent {
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                val player = androidx.compose.runtime.remember {
                    ConversationPlayer(context, scope, state.chat, MessageCatalog { _, _ -> error("Offline fixture") },
                        createPlayer = {
                            android.media.MediaPlayer().apply {
                                setOnInfoListener { _, what, _ ->
                                    if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START)
                                        rendering.countDown()
                                    false
                                }
                            }
                        },
                        prepareSource = { _, media, _, _, _ ->
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                test.context.assets.openFd("mimp-video-test.mp4").use { asset ->
                                    media.setDataSource(asset.fileDescriptor, asset.startOffset, asset.length)
                                }
                                media.prepare()
                            }
                        }
                    )
                }
                androidx.compose.runtime.LaunchedEffect(player) { player.open("11", video) }
                androidx.compose.runtime.DisposableEffect(player) { onDispose { player.stop() } }
                MimpTheme {
                    if (player.video == null) BasicText(closed) else VideoOverlay(player)
                }
            }
        }
        waitFor("Закрыть видео")
        check(rendering.await(8, TimeUnit.SECONDS)) { "No decoded video frame on the texture" }
        val rect = bounds(checkNotNull(ui.rootInActiveWindow))
        val x = rect.centerX()
        shell("input swipe $x ${rect.centerY() - rect.height()/5} $x ${rect.centerY() + rect.height()/4} 360")
        waitFor(closed)
        report("Android MediaPlayer decoded a local MP4, rendered a frame and closed on downward drag")
    }

    private fun verifyPhotoViewerDrag(activity: MainActivity) {
        // Mount the real fullscreen Dialog/Pager without remote media or a production test hook.
        val photos = (1..2).map { ChatAttachment.Photo(it.toBigInteger(), null, null, 320, 240) }
        val visible = mutableStateOf(true)
        val initialPage = mutableStateOf(0)
        val dismissals = AtomicInteger()
        val closed = "MICA_TEST_D photo viewer closed"
        test.runOnMainSync {
            activity.setContent {
                MimpTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        if (visible.value) PhotoViewer(photos, initialIndex = initialPage.value) {
                            dismissals.incrementAndGet()
                            visible.value = false
                        } else BasicText(closed)
                    }
                }
            }
        }
        waitFor("1 из 2")
        waitFor("Не удалось загрузить фото")
        val window = bounds(checkNotNull(ui.rootInActiveWindow))
        check(!window.isEmpty)
        fun swipe(fromX: Float, fromY: Float, toX: Float, toY: Float) {
            fun x(fraction: Float) = window.left + (window.width() * fraction).toInt()
            fun y(fraction: Float) = window.top + (window.height() * fraction).toInt()
            shell("input swipe ${x(fromX)} ${y(fromY)} ${x(toX)} ${y(toY)} 380")
        }
        // Gesture starts inside the content, away from bars, system edges, and Retry.
        swipe(.5f, .73f, .5f, .27f)
        waitFor("Закрыть фото")
        swipe(.78f, .30f, .22f, .30f)
        waitUntil("photo 2 of 2 after horizontal swipe from photo 1") { node("2 из 2") != null }
        check(dismissals.get() == 0) { "An upward or horizontal gesture dismissed the viewer" }

        // The page label can update before fling finishes. Use a fresh, idle opening on page 2.
        click("Закрыть фото")
        waitFor(closed)
        check(dismissals.get() == 1) { "The close button did not dismiss exactly once" }
        test.runOnMainSync {
            initialPage.value = 1
            visible.value = true
        }
        waitUntil("photo 2 of 2 on fresh opening with initialPage=1") { node("2 из 2") != null }
        waitFor("Не удалось загрузить фото")
        swipe(.5f, .26f, .5f, .73f)
        waitFor(closed)
        check(dismissals.get() == 2) { "Downward drag did not dismiss the new opening exactly once" }
        report("fullscreen photo placeholder keeps horizontal paging; a fresh opening dismisses on downward drag")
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
    // Compose can expose the label as a virtual child of the semantic owner.
    // Do not match arbitrary descendants: the containing pane has many labeled controls.
    private fun AccessibilityNodeInfo.hasDirectDescription(expected: String): Boolean =
        contentDescription?.toString() == expected || (contentDescription == null &&
            (0 until childCount).any { getChild(it)?.contentDescription?.toString() == expected })

    private fun performChatAction(chat: String, action: String) {
        waitUntil("chat accessibility action $action") {
            val row = nodes().firstOrNull { candidate ->
                candidate.hasDirectDescription(chat) && candidate.actionList.any { it.label?.toString() == action }
            }
            val button = row?.actionList?.firstOrNull { it.label?.toString() == action }
            row != null && button != null && row.performAction(button.id)
        }
    }
    private fun editableForLabel(label: String) = nodes().firstOrNull {
        it.isEditable && it.hasDirectDescription(label)
    }
    private fun pollField(label: String) = editableForLabel(label)

    private fun enterPollField(label: String, value: String) {
        waitUntil("editable poll field $label") { pollField(label) != null }
        check(checkNotNull(pollField(label)).performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }
        )) { "Could not set poll field: $label" }
        waitUntil("updated poll field $label") { pollField(label)?.text?.toString() == value }
    }

    private fun clickableNode(label: String): AccessibilityNodeInfo? {
        var target = node(label)
        while (target != null && !target.isClickable) target = target.parent
        return target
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
            val target = clickableNode(label)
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
    private fun verifyComposerEmoji() {
        val full = "a".repeat(4096)
        enter(full)
        waitUntil("full composer draft") { nodes().any { it.isEditable && it.text?.toString() == full } }
        click("Эмодзи и стикеры")
        waitUntil("one visible emoji-picker close control") {
            val buttons = nodes().filter { it.isClickable }
            buttons.count { it.contentDescription?.toString() == "Закрыть панель" } == 1 &&
                buttons.none { it.contentDescription?.toString() == "Эмодзи и стикеры" }
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val maxPanelPx = kotlin.math.ceil(244 * context.resources.displayMetrics.density).toInt() + 2
            waitUntil("compact emoji pane") {
                nodes().any { it.paneTitle?.toString() == "Эмодзи и стикеры" &&
                    bounds(it).height() in 1..maxPanelPx }
            }
        }
        click("😀")
        waitFor("В черновике не осталось места для этого эмодзи. Сократите текст или выделите фрагмент для замены.")
        waitFor("😀") // rejection leaves the picker available
        check(nodes().any { it.isEditable && it.text?.toString() == full })
        click("Закрыть панель")
        waitAbsent("Закрыть панель")
        waitFor("Эмодзи и стикеры")

        val input = "A🙂B"
        enter(input)
        waitUntil("emoji replacement draft") { nodes().any { it.isEditable && it.text?.toString() == input } }
        val field = nodes().first { it.isEditable && it.text?.toString() == input }
        check(field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 1)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 3)
        }))
        waitUntil("selected original emoji") {
            nodes().any { it.isEditable && it.text?.toString() == input &&
                it.textSelectionStart == 1 && it.textSelectionEnd == 3 }
        }
        click("Эмодзи и стикеры")
        click("😀")
        waitAbsent("Закрыть панель")
        waitUntil("emoji replaced selection and moved cursor") {
            nodes().any { it.isEditable && it.text?.toString() == "A😀B" &&
                it.textSelectionStart == 3 && it.textSelectionEnd == 3 }
        }
        report("emoji preserves a full draft on rejection and replaces selected text on success")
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
private const val photoSelectionAnchor = "MICA_TEST_D photo selection anchor"

private fun mediaFixtureUrl(index: Int) = "https://fixture.invalid/mimp-$index.png"

private class ActionsWire : WireTransport {
    @Volatile var mediaFlow = false
    private fun fixturePhoto(index: Int) = LocalContract.fields(
        "_type" to Value.Text("PHOTO"), "photoId" to num(index.toLong()),
        "width" to num(480), "height" to num(240), "previewUrl" to Value.Text(mediaFixtureUrl(index))
    )
    fun emitPhoto() = emitEvent(128, LocalContract.fields("chatId" to num(1),
        "message" to msg(14, "Новое фото", 8, 1, "attaches" to Value.Array(listOf(fixturePhoto(3))))))

    var workspace = false
    @Volatile var selectionPhoto = false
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
    @Volatile var deferGroupHistory = false
    @Volatile var delayedHistory: ByteArray? = null
    fun releaseHistory() {
        deferGroupHistory = false
        listener.binary(checkNotNull(delayedHistory))
        delayedHistory = null
    }
    @Volatile var deferReactionRemoval = false
    @Volatile private var delayedReactionRemoval: ByteArray? = null
    val reactionRemovalPending: Boolean get() = delayedReactionRemoval != null
    fun releaseReactionRemoval() {
        deferReactionRemoval = false
        val response = checkNotNull(delayedReactionRemoval)
        delayedReactionRemoval = null
        listener.binary(response)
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
            180 -> if (payload["chatId"] == num(3)) {
                fun info(emoji: String, count: Long, mine: Boolean) = LocalContract.fields(
                    "counters" to Value.Array(listOf(LocalContract.fields("reaction" to Value.Text(emoji),
                        "count" to num(count)))), "totalCount" to num(count),
                    "yourReaction" to if (mine) Value.Text(emoji) else Value.Nil)
                LocalContract.fields("messagesReactions" to LocalContract.fields(
                    "49" to info("🔥", 2, false), "50" to info("👍", 1, true)))
            } else LocalContract.fields()
            32 -> LocalContract.fields("contacts" to Value.Array(listOf(
                LocalContract.fields("id" to num(8), "names" to Value.Array(listOf(
                    LocalContract.fields("firstName" to Value.Text("Лена"), "lastName" to Value.Text("Морозова"))))),
                LocalContract.fields("id" to num(9), "name" to Value.Text("Кирилл Сергеев"))
            )))
            49 -> if (mediaFlow && payload["chatId"] == num(1)) LocalContract.fields("messages" to Value.Array(listOf(
                msg(10, "Фотографии с прогулки", 8, 1, "attaches" to Value.Array(listOf(fixturePhoto(1), fixturePhoto(2)))),
                msg(11, "", 7, 1, "attaches" to Value.Array(listOf(LocalContract.fields(
                    "_type" to Value.Text("VIDEO"), "videoId" to num(1), "width" to num(480), "height" to num(240),
                    "duration" to num(3))))),
                msg(12, "Сохранишь себе?", 8)
            ))) else if (selectionPhoto && payload["chatId"] == num(2)) LocalContract.fields("messages" to Value.Array(listOf(
                msg(90, photoSelectionAnchor, 7, 2),
                msg(91, "", 8, 2, "attaches" to Value.Array(listOf(LocalContract.fields(
                    "_type" to Value.Text("PHOTO"), "photoId" to num(1), "width" to num(200), "height" to num(100),
                    // The image loader rejects this host before DNS; no image/network stub is needed.
                    "previewUrl" to Value.Text("https://fixture.invalid/mimp-photo-selection.png")
                ))))
            ))) else if (workspace && payload["chatId"] == num(3)) LocalContract.fields("messages" to Value.Array(
                List(40) { msg(it + 1L, "Макет · версия ${it + 1}", if (it % 2 == 0) 8 else 9, 3) } + listOf(
                    msg(41,"Собрал новые экраны. Посмотрите, когда будет время.",9,3),
                    msg(42,"Могу проверить на небольшом телефоне.",8,3),
                    msg(43,"Уже открыла переписку.",8,3),
                    msg(44,"Как теперь выглядит список чатов?",7,3),
                    msg(45,"Значительно лучше. Названия читаются целиком.",8,3),
                    msg(46,"А аватары видны?",7,3),
                    msg(47,"Да, даже после перезапуска.",9,3),
                    msg(48,"",9,3,"attaches" to Value.Array(listOf(LocalContract.fields(
                        "_type" to Value.Text("AUDIO"), "audioId" to num(412), "duration" to num(17000),
                        "wave" to Value.Binary(ByteArray(80) { i ->
                            if (i % 19 < 4) 4 else (20 + i * 47 % 106).toByte()
                        }))))),
                    msg(49,"Осталось проверить на планшете.",8,3),
                    msg(50,"Успеваем к пятнице?",8,3)
                ))) else LocalContract.fields("messages" to Value.Array(if (workspace) sampleMessages() else listOf(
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
        val response = PacketCodec.encode(packet.copy(command = 1, body = body))
        when {
            deferGroupHistory && packet.opcode == 49 && payload["chatId"] == num(if (mediaFlow) 1 else 3) -> delayedHistory = response
            deferReactionRemoval && packet.opcode == 179 -> delayedReactionRemoval = response
            else -> listener.binary(response)
        }
        return CompletableFuture.completedFuture(Unit)
    }
    private fun emitEvent(opcode: Int, body: Value) {
        listener.binary(PacketCodec.encode(Packet(MaxClientCompatibility.WIRE_VERSION, 0, 0, opcode, body)))
    }
    fun emitReactions() = emitEvent(155, LocalContract.fields(
        "chatId" to num(1), "messageId" to num(11), "counters" to Value.Array(listOf(
            LocalContract.fields("reaction" to Value.Text("🔥"), "count" to num(2))))))
    fun emitOldOriginal() = emitEvent(128, LocalContract.fields(
        "chatId" to num(1), "message" to msg(10, "MICA_TEST_D original", 7)))
    override fun ping(): CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    override fun abort(problem: NetworkProblem) = Unit
    override fun close() = Unit
}
