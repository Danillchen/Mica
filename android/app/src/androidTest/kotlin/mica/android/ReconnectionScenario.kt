package mica.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import mica.network.*
import mica.protocol.*

internal class ReconnectionScenario(private val test: Instrumentation) {
    private val ui get() = test.uiAutomation
    private val count = AtomicInteger()
    private val active = AtomicInteger()
    private val maxActive = AtomicInteger()
    private lateinit var wire: RecoveryWire

    fun run() {
        val output = Bundle()
        var activity: Activity? = null
        var passed = false
        try {
            ChatsViewModel.testRepository = ChatRepository({ object : SessionVault {
                override fun load() = "fixture-F".encodeToByteArray()
                override fun save(token: ByteArray) = Unit
                override fun clear() = error("Fixture session must survive reconnection")
            } }) {
                RecoveryWire(count.incrementAndGet(), active, maxActive).also { wire = it }
                    .let { Network(it, ProtocolLog {}, MaxMobileContract(DeviceProfile())) }
            }
            activity = test.startActivitySync(Intent(test.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val search = bounds(waitFor("Поиск по чатам"))
            SystemClock.sleep(350)
            shell("input tap ${search.centerX()} ${search.bottom + 155}")
            val original = bounds(waitFor("MICA_TEST_F original"))
            shell("input swipe ${original.centerX()} ${original.centerY()} ${original.centerX()} ${original.centerY()} 720")
            tap("Ответить")
            waitFor("Ответ • Вы")
            tap("Прикрепить вложение")
            tap("Фотография")
            tap("Добавить · 1")
            waitFor("Удалить вложение")
            val input = waitNode("composer") { it.isEditable }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "MICA_TEST_F draft")
            }
            check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            waitFor("MICA_TEST_F draft")

            waitFor("👍 1")
            wire.disconnect()
            waitFor("Переподключение…")
            waitFor("MICA_TEST_F recovered")
            waitFor("👍 3")
            waitFor("MICA_TEST_F draft")
            waitFor("Ответ • Вы")
            waitFor("Удалить вложение")
            check(count.get() == 2 && maxActive.get() == 1)
            check(active.get() == 1)

            test.runOnMainSync { check(activity.moveTaskToBack(true)) }
            val stopDeadline = SystemClock.uptimeMillis() + 10_000
            while (active.get() != 0 && SystemClock.uptimeMillis() < stopDeadline) SystemClock.sleep(100)
            check(active.get() == 0) { "Transport remained open in background" }
            shell("am start -n mica.android/.MainActivity")
            waitFor("MICA_TEST_F recovered")
            waitFor("👍 3")
            waitFor("MICA_TEST_F draft")
            waitFor("Ответ • Вы")
            waitFor("Удалить вложение")
            check(count.get() == 3 && maxActive.get() == 1)
            check(active.get() == 1)
            passed = true
            output.putString("stream", "\nPASS server disconnect, refreshed history, same chat, draft, reply and attachment, background and foreground, one active transport\n")
        } catch (error: Throwable) {
            output.putString("stream", "\nFAIL ${error.message} at ${error.stackTrace.firstOrNull()}\n")
        } finally {
            activity?.let { test.runOnMainSync { it.finish() } }
            ChatsViewModel.testRepository = null
        }
        test.finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, output)
    }

    private fun nodes(): List<AccessibilityNodeInfo> = buildList {
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            if (node.isVisibleToUser) add(node)
            repeat(node.childCount) { visit(node.getChild(it)) }
        }
        visit(ui.rootInActiveWindow)
    }

    private fun waitFor(label: String) = waitNode(label) {
        it.text?.toString() == label || it.contentDescription?.toString() == label
    }

    private fun waitNode(label: String, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val end = SystemClock.uptimeMillis() + 12_000
        while (SystemClock.uptimeMillis() < end) {
            nodes().firstOrNull(match)?.let { return it }
            SystemClock.sleep(90)
        }
        error("Missing UI: $label")
    }

    private fun tap(label: String) {
        val found = waitFor(label)
        if (!found.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            val rect = bounds(found)
            shell("input tap ${rect.centerX()} ${rect.centerY()}")
        }
    }

    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).use { it.readBytes() }
    }
}

private class RecoveryWire(
    private val generation: Int,
    private val active: AtomicInteger,
    private val maxActive: AtomicInteger
) : WireTransport {
    private lateinit var listener: TransportListener
    private val connected = java.util.concurrent.atomic.AtomicBoolean()
    private val now = 1_765_000_000_000L
    private fun num(value: Long) = Value.Integer(value.toBigInteger())
    private fun msg(id: Long, text: String) = LocalContract.fields(
        "reactionInfo" to if (id == 10L) LocalContract.fields(
            "counters" to Value.Array(listOf(LocalContract.fields(
                "reaction" to Value.Text("👍"), "count" to num(if (generation == 1) 1 else 3)))))
        else Value.Nil,
        "id" to num(id), "chatId" to num(1), "sender" to num(7), "time" to num(now + id), "text" to Value.Text(text)
    )

    override fun connect(listener: TransportListener) {
        this.listener = listener
        check(connected.compareAndSet(false, true))
        val connections = active.incrementAndGet()
        maxActive.updateAndGet { maxOf(it, connections) }
    }

    override fun send(bytes: ByteArray): CompletableFuture<Unit> {
        val packet = PacketCodec.decode(bytes)
        val latest = if (generation == 1) msg(10, "MICA_TEST_F original") else msg(11, "MICA_TEST_F recovered")
        val body = when (packet.opcode) {
            19 -> LocalContract.fields(
                "profile" to LocalContract.fields("contact" to LocalContract.fields("id" to num(7))),
                "chats" to Value.Array(listOf(LocalContract.fields(
                    "id" to num(1), "type" to Value.Text("DIALOG"),
                    "title" to Value.Text("Тест синхронизации Mica"), "lastMessage" to latest
                )))
            )
            49, 71 -> LocalContract.fields("messages" to Value.Array(
                listOf(msg(10, "MICA_TEST_F original"), latest).distinct()
            ))
            else -> LocalContract.fields()
        }
        listener.binary(PacketCodec.encode(packet.copy(command = 1, body = body)))
        return CompletableFuture.completedFuture(Unit)
    }
    fun disconnect() = listener.failed(NetworkProblem.TCP)
    override fun ping(): CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    override fun abort(problem: NetworkProblem) = close()
    override fun close() {
        if (connected.compareAndSet(true, false)) active.decrementAndGet()
    }
}
