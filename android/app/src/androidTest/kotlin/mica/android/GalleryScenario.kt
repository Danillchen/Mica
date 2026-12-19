package mica.android

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import mica.network.*
import mica.protocol.*

internal class GalleryScenario(private val test: Instrumentation) {
    private val ui get() = test.uiAutomation
    private val context get() = test.targetContext
    private val results = mutableListOf<String>()

    fun lookupFavorite() {
        val output = Bundle()
        var activity: Activity? = null
        try {
            activity = test.startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitFor("Поиск по чатам")
            val input = waitForNode("chat search input") { it.isEditable }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Избранное")
            }
            check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            SystemClock.sleep(1000)
            val favorite = nodes().any { it.text?.toString()?.contains("Избранное") == true && !it.isEditable }
            output.putString("stream", "\nExact favorite search result: $favorite, empty results: ${find("Чаты не найдены") != null}\n")
        } catch (error: Throwable) {
            output.putString("failure", error.message)
        } finally {
            activity?.let { test.runOnMainSync { it.finish() } }
        }
        test.finish(Activity.RESULT_OK, output)
    }
    fun run() {
        val activity = AtomicReference<Activity?>()
        val output = Bundle()
        var passed = false
        var failure = ""
        try {
            ChatsViewModel.testRepository = ChatRepository({ object : SessionVault {
                override fun load() = "synthetic-gallery-session".encodeToByteArray()
                override fun save(token: ByteArray) = Unit
                override fun clear() = Unit
            } }) { Network(GalleryWire(), ProtocolLog {}, MaxMobileContract(DeviceProfile())) }
            activity.set(test.startActivitySync(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
            // The first row's physical offset varies with density and display size.
            waitFor("Поиск по чатам")
            click("Тест галереи Mimp")
            waitFor("Меню переписки")
            click("Прикрепить вложение")
            waitFor("Галерея")
            if (find("Разрешить доступ") != null) {
                click("Разрешить доступ")
                val allow = waitForNode("allow all photos permission") {
                    it.viewIdResourceName?.endsWith(":id/permission_allow_all_button") == true ||
                        it.viewIdResourceName?.endsWith(":id/permission_allow_button") == true ||
                        it.text?.toString()?.lowercase() in setOf("allow all", "allow all photos", "разрешить все", "разрешить доступ ко всем фото")
                }
                tap(allow)
            }
            waitFor("Фотография")
            report("paperclip, in-app MediaStore and permission")
            capture("gallery")
            val tiles = galleryTiles()
            check(tiles.size >= 3) { "Less than three visible thumbnails" }
            val tilePositions = tiles.take(3).map(::bounds)
            tilePositions.forEach { tap(it.centerX(), it.centerY()) }
            waitFor("Добавить · 3")
            check(numbers().containsAll(listOf(1, 2, 3)))
            tap(tilePositions[1].centerX(), tilePositions[1].centerY())
            waitFor("Добавить · 2")
            check(numbers().containsAll(listOf(1, 2)) && 3 !in numbers())
            val selectedBeforeRecreation = selectedTilePositions(waitForSelectedGalleryTiles(2))
            report("single and multiple selection, numbering and deselection")
            capture("selection")

            click("Файлы")
            waitFor("Выбрать файл")
            capture("files")
            check(GalleryPermissions.current(context) == GalleryAccess.Full) {
                "The gallery recreation fixture requires full access to the emulator's test photos"
            }
            recreateGalleryActivity(activity)
            // Do not open the sheet again here: doing so could hide a failure to restore it.
            waitFor("Выбрать файл")
            click("Галерея")
            waitFor("Добавить · 2")
            val restoredTiles = waitForSelectedGalleryTiles(2)
            check(selectedTilePositions(restoredTiles) == selectedBeforeRecreation) {
                "Recreated gallery selected different photos"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val order = selectedBeforeRecreation.map { restoredTiles[it].photoControl().stateDescription?.toString() }
                check(order == listOf("Выбрана под номером 1", "Выбрана под номером 2")) {
                    "Recreated gallery changed photo selection order: $order"
                }
            }
            report("activity recreation preserves the open attachment sheet, its tab and photo selection order")
            val handle = bounds(waitFor("Развернуть панель"))
            swipe(handle.centerX(), handle.centerY(), handle.centerY() - 340)
            waitFor("Свернуть панель")
            test.waitForIdleSync()
            SystemClock.sleep(350)
            val shown = nodes().count { it.contentDescription?.toString() == "Фотография" }
            check(shown >= 10) { "Expected fixtures in expanded gallery, got $shown" }
            for (tile in nodes().filter { it.contentDescription?.toString() == "Фотография" }) {
                if (!tile.photoSelected() && tap(tile)) SystemClock.sleep(35)
                if (find("Добавить · 10") != null) break
            }
            waitFor("Добавить · 10")
            nodes().firstOrNull { it.contentDescription?.toString() == "Фотография" && !it.photoSelected() }?.let(::tap)
            waitFor("Добавить · 10")
            report("tabs, expansion and selection limit")
            click("Свернуть панель")
            waitFor("Развернуть панель")
            test.waitForIdleSync()
            SystemClock.sleep(350)
            val compact = bounds(waitFor("Развернуть панель"))
            swipe(compact.centerX(), compact.centerY(), compact.centerY() + 340)
            waitAbsent("Галерея")
            click("Прикрепить вложение")
            waitFor("Фотография")
            check(nodes().none {
                it.contentDescription?.toString() == "Фотография" && it.photoSelected()
            }) { "Closing the sheet retained unconfirmed selections" }
            click("Закрыть панель вложений")
            waitAbsent("Галерея")
            click("Прикрепить вложение")
            back()
            waitAbsent("Галерея")
            report("collapse, swipe down, background and Back")

            click("Прикрепить вложение")
            waitFor("Фотография")
            val preparedTiles = galleryTiles().take(2)
            check(preparedTiles.size == 2)
            preparedTiles.map(::bounds).forEach { check(tap(it.centerX(), it.centerY())) }
            click("Добавить · 2")
            waitAbsent("Галерея")
            val firstRemove = waitForNode("first attachment remove") {
                it.contentDescription?.toString()?.startsWith("Удалить вложение 1 из 2") == true
            }
            val secondRemove = waitForNode("second attachment remove") {
                it.contentDescription?.toString()?.startsWith("Удалить вложение 2 из 2") == true
            }
            check(firstRemove.contentDescription != secondRemove.contentDescription)
            val attachmentIds = stagedAttachments(activity).map { it.id }
            check(attachmentIds.size == 2)
            if (!secondRemove.performAction(AccessibilityNodeInfo.ACTION_CLICK)) check(tap(secondRemove))
            waitFor("Удалить вложение")
            check(stagedAttachments(activity).map { it.id } == listOf(attachmentIds.first())) {
                "Accessible removal of the second photo must keep the first one"
            }
            report("two staged attachments have distinct accessible remove actions")
            waitFor("Отправить сообщение")
            click("Прикрепить вложение")
            click("Файлы")
            click("Выбрать файл")
            SystemClock.sleep(1400)
            check(ui.rootInActiveWindow?.packageName?.toString() != context.packageName) { "SAF did not open" }
            repeat(3) {
                if (ui.rootInActiveWindow?.packageName?.toString() != context.packageName) {
                    back()
                    SystemClock.sleep(500)
                }
            }
            waitFor("Прикрепить вложение")
            check(waitFor("Отправить сообщение").isEnabled) { "Composer lost its attached photo" }
            check(find("Удалить вложение") != null) { "Cancelled system picker removed a staged attachment" }
            report("photo preparation, composer and SAF cancellation")

            val input = waitForNode("composer input") { it.isEditable }
            tap(input)
            val textArgs = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Mica gallery fixture")
            }
            check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, textArgs))
            click("Прикрепить вложение")
            waitFor("Фотография")
            report("open sheet with keyboard and composer draft")
            click("Закрыть панель вложений")
            waitAbsent("Галерея")

            val stagedPhoto = stagedAttachments(activity).single()
            check(stagedPhoto.type == OutgoingAttachmentType.Photo)
            selectFixtureDocument()
            recreateGalleryActivity(activity)
            waitFor("Заменить вложения?")
            check(stagedAttachments(activity).map { it.id } == listOf(stagedPhoto.id)) {
                "Activity recreation replaced the staged photo before the user answered"
            }
            click("Отмена")
            waitAbsent("Заменить вложения?")
            check(waitFor("Отправить сообщение").isEnabled)
            check(stagedAttachments(activity).map { it.id } == listOf(stagedPhoto.id)) {
                "Canceling the restored confirmation did not preserve the original photo"
            }

            selectFixtureDocument()
            recreateGalleryActivity(activity)
            waitFor("Заменить вложения?")
            check(stagedAttachments(activity).map { it.id } == listOf(stagedPhoto.id))
            click("Заменить")
            waitForNode("attached fixture document") { it.text?.toString()?.contains(FIXTURE_DOCUMENT) == true }
            val stagedDocument = stagedAttachments(activity).single()
            check(stagedDocument.type == OutgoingAttachmentType.File && stagedDocument.name == FIXTURE_DOCUMENT) {
                "Confirming the restored dialog did not replace the photo with the selected document"
            }
            report("activity recreation preserves the attachment replacement approval; cancel keeps the photo, confirm replaces it")

            passed = true
        } catch (error: Throwable) {
            failure = "${error.javaClass.simpleName}: ${error.message} at ${error.stackTrace.firstOrNull()}"
            runCatching { capture("failure") }
        } finally {
            output.putString("stream", "\nGallery checks: ${results.joinToString("; ")}\n$failure\n")
            activity.get()?.let { test.runOnMainSync { it.finish() } }
            ChatsViewModel.testRepository = null
        }
        test.finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, output)
    }

    private fun recreateGalleryActivity(current: AtomicReference<Activity?>) {
        val previous = checkNotNull(current.get())
        val application = previous.application
        val resumed = CountDownLatch(1)
        val listener = object : Application.ActivityLifecycleCallbacks {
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
                application.registerActivityLifecycleCallbacks(listener)
                previous.recreate()
            }
            check(resumed.await(12, TimeUnit.SECONDS)) { "Recreated gallery activity did not resume" }
            test.waitForIdleSync()
        } finally {
            test.runOnMainSync { application.unregisterActivityLifecycleCallbacks(listener) }
        }
    }

    private fun stagedAttachments(current: AtomicReference<Activity?>): List<OutgoingAttachment> {
        var result = emptyList<OutgoingAttachment>()
        test.runOnMainSync {
            val activity = checkNotNull(current.get()) as MainActivity
            val model = ViewModelProvider(activity)[ChatsViewModel::class.java]
            val chat = checkNotNull(model.conversation.value).chat
            result = model.outgoingAttachments.value[chat.id].orEmpty()
        }
        return result
    }

    private fun selectFixtureDocument() {
        click("Прикрепить вложение")
        click("Файлы")
        click("Выбрать файл")
        val file = FIXTURE_DOCUMENT
        SystemClock.sleep(650)
        if (find(file) == null) {
            shellTap(waitForNode("SAF drawer") {
                it.contentDescription?.toString() in setOf("Show roots", "Показать корневые папки", "Открыть меню навигации") ||
                    it.viewIdResourceName?.endsWith(":id/toolbar") == true
            })
            val downloads = waitForNode("SAF Downloads") {
                it.text?.toString() in setOf("Downloads", "Загрузки", "Скачанные файлы")
            }
            shellTap(downloads)
            if (find(file) == null) {
                val folder = waitForNode("MicaE fixture folder") {
                    it.text?.toString() == "MicaE" || it.contentDescription?.toString()?.contains("MicaE") == true
                }
                shellTap(folder)
            }
        }
        val document = waitForNode(file) {
            it.text?.toString()?.contains(file) == true || it.contentDescription?.toString()?.contains(file) == true
        }
        val position = bounds(document)
        val x = position.centerX()
        val y = position.centerY()
        ui.executeShellCommand("input swipe $x $y $x $y 750").close()
        val add = waitForNode("SAF confirm file selection") {
            it.viewIdResourceName?.endsWith(":id/action_menu_select") == true && it.isEnabled
        }
        if (!add.performAction(AccessibilityNodeInfo.ACTION_CLICK)) shellTap(add)
        waitFor("Заменить вложения?")
    }
    private fun report(message: String) {
        results += message
        test.sendStatus(0, Bundle().apply { putString("stream", "\nPASS $message\n") })
    }

    private fun shellTap(node: AccessibilityNodeInfo) {
        val rect = bounds(node)
        ui.executeShellCommand("input tap ${rect.centerX()} ${rect.centerY()}").close()
        SystemClock.sleep(450)
    }

    private fun bounds(node: AccessibilityNodeInfo): Rect = Rect().also(node::getBoundsInScreen)

    // Compose may export the photo label on a virtual child of the actual checkbox.
    private fun AccessibilityNodeInfo.photoControl() = if (isCheckable) this else
        checkNotNull(parent).also { check(it.isCheckable) { "Photo label is not owned by a checkbox" } }
    private fun AccessibilityNodeInfo.photoSelected(): Boolean = photoControl().isChecked

    private fun galleryTiles() = nodes().filter { it.contentDescription?.toString() == "Фотография" }
    private fun selectedTilePositions(tiles: List<AccessibilityNodeInfo>) =
        tiles.mapIndexedNotNull { index, tile -> index.takeIf { tile.photoSelected() } }
    private fun waitForSelectedGalleryTiles(count: Int): List<AccessibilityNodeInfo> {
        val end = SystemClock.uptimeMillis() + 12000
        do {
            val tiles = galleryTiles()
            if (tiles.count { it.photoSelected() } == count) return tiles
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < end)
        error("Missing UI: $count selected gallery photos")
    }

    private fun nodes(): List<AccessibilityNodeInfo> = buildList {
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (node.isVisibleToUser) add(node)
            repeat(node.childCount) { visit(node.getChild(it)) }
        }
        visit(ui.rootInActiveWindow)
    }

    private fun label(node: AccessibilityNodeInfo) = node.text?.toString() ?: node.contentDescription?.toString()
    private fun find(text: String) = nodes().firstOrNull { label(it).equals(text, ignoreCase = true) || it.contentDescription?.toString().equals(text, ignoreCase = true) }
    private fun waitFor(text: String) = waitForNode(text) { label(it).equals(text, ignoreCase = true) || it.contentDescription?.toString().equals(text, ignoreCase = true) }
    private fun waitForNode(name: String, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val end = SystemClock.uptimeMillis() + 12000
        do {
            nodes().firstOrNull(match)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < end)
        error("Missing UI: $name")
    }
    private fun waitAbsent(text: String) {
        val end = SystemClock.uptimeMillis() + 3000
        do {
            if (find(text) == null) { SystemClock.sleep(280); return }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < end)
        error("Unexpected UI: $text")
    }
    private fun numbers() = nodes().mapNotNull { label(it)?.toIntOrNull() }
    private fun click(text: String) {
        val node = waitFor(text)
        if (!node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) check(tap(node))
    }
    private fun tap(node: AccessibilityNodeInfo): Boolean {
        val rect = bounds(node)
        return !rect.isEmpty && tap(rect.centerX(), rect.centerY())
    }
    private fun tap(x: Int, y: Int): Boolean {
        val time = SystemClock.uptimeMillis()
        return event(time, MotionEvent.ACTION_DOWN, x, y) && event(time, MotionEvent.ACTION_UP, x, y)
    }
    private fun swipe(x: Int, from: Int, to: Int) {
        val time = SystemClock.uptimeMillis()
        check(event(time, MotionEvent.ACTION_DOWN, x, from))
        for (i in 1..14) {
            SystemClock.sleep(16)
            check(event(time, MotionEvent.ACTION_MOVE, x, from + (to - from) * i / 14))
        }
        check(event(time, MotionEvent.ACTION_UP, x, to))
    }
    private fun event(time: Long, action: Int, x: Int, y: Int): Boolean {
        val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        return ui.injectInputEvent(event, true).also { event.recycle() }
    }
    private fun back() {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("input keyevent 4")).use { it.readBytes() }
    }
    private fun capture(name: String) {
        SystemClock.sleep(400)
        val screenshot = checkNotNull(ui.takeScreenshot())
        File(context.cacheDir, "mica-e-$name.png").outputStream().use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screenshot.recycle()
    }

    private companion object {
        const val FIXTURE_DOCUMENT = "mica-e-document.txt"
    }
}

private class GalleryWire : WireTransport {
    private lateinit var listener: TransportListener
    override fun connect(listener: TransportListener) { this.listener = listener }
    override fun send(bytes: ByteArray): CompletableFuture<Unit> {
        val packet = PacketCodec.decode(bytes)
        val id = Value.Integer(1.toBigInteger())
        val body = when (packet.opcode) {
            6 -> LocalContract.fields()
            19 -> LocalContract.fields(
                "profile" to LocalContract.fields("contact" to LocalContract.fields("id" to id)),
                "chats" to Value.Array(listOf(LocalContract.fields(
                    "id" to id, "type" to Value.Text("DIALOG"),
                    "title" to Value.Text("Тест галереи Mimp")
                )))
            )
            49 -> LocalContract.fields("messages" to Value.Array(emptyList()))
            else -> LocalContract.fields()
        }
        listener.binary(PacketCodec.encode(packet.copy(command = 1, body = body)))
        return CompletableFuture.completedFuture(Unit)
    }
    override fun ping(): CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    override fun abort(problem: NetworkProblem) = Unit
    override fun close() = Unit
}
