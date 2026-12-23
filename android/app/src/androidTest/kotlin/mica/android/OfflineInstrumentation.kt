package mica.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import mica.network.*
import mica.protocol.*

class OfflineInstrumentation : Instrumentation() {
    private var galleryMode: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        galleryMode = arguments?.getString("gallery")
        start()
    }

    override fun onStart() {
        when (galleryMode) {
            "fixture" -> return GalleryScenario(this).run()
            "profiles" -> return MessageActionsScenario(this).run(workspace = true, profiles = true)
            "showcase" -> return MessageActionsScenario(this).run(workspace = true, profiles = true, interactive = true)
            "workspace" -> return MessageActionsScenario(this).run(workspace = true)
            "chat-tools" -> return MessageActionsScenario(this).run(extended = true)
            "media-flow" -> return MessageActionsScenario(this).run(mediaFlow = true)
            "photo-viewer" -> return MessageActionsScenario(this).run(viewerOnly = true)
            "message-actions" -> return MessageActionsScenario(this).run()
            "reconnect" -> return ReconnectionScenario(this).run()
            "security" -> return SecurityScenario(this).run()
            "lookup" -> return GalleryScenario(this).lookupFavorite()
        }
        var activity: Activity? = null
        val output = Bundle()
        var passed = false
        val storage = AndroidSessionStore(targetContext, "mica-stage52-test-session")
        try {
            storage.clear()
            verifyCachedClientProfile()
            val native = KolibriNative.create()
            check(native != 0L)
            KolibriNative.close(native)
            val operations = CopyOnWriteArrayList<Int>()
            val failureMode = java.util.concurrent.atomic.AtomicInteger()
            NetDiagnostics.write("FIXTURE BEGIN")
            val repository = ChatRepository({ storage }) {
                Network(FixtureWire(operations, failureMode.get()), ProtocolLog {}, MaxMobileContract(DeviceProfile()), NetDiagnostics::write)
            }
            ChatsViewModel.testRepository = repository
            activity = launch()
            capture("phone", "Номер телефона")
            enter("Номер телефона", "+12025550101", "Получить код")
            capture("sms", "Код подтверждения")
            enter("Код подтверждения", "123456", "Продолжить")
            capture("2fa", "Пароль двухфакторной защиты")
            enter("Пароль двухфакторной защиты", "synthetic-password", "Продолжить")
            waitFor("Избранное")
            capture("mimp", "Mimp")
            val search = waitFor("Поиск по чатам", editable = true)
            val query = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "нет совпадений")
            }
            check(search.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, query))
            waitFor("Чаты не найдены")
            click("Очистить поиск")
            waitFor("Избранное")
            check(operations.take(5) == listOf(6, 17, 18, 115, 19))
            check(storage.load()?.contentEquals("synthetic-renewed".encodeToByteArray()) == true)
            val before = activity
            runOnMainSync { before.finish() }
            waitForIdleSync()
            activity = launch()
            waitFor("Избранное")
            check(operations.drop(5).take(2) == listOf(6, 19))
            click("Меню")
            click("Сбросить сессию")
            click("Подтвердить сброс")
            waitFor("Номер телефона")
            check(storage.load() == null)
            failureMode.set(1)
            enter("Номер телефона", "+12025550101", "Получить код")
            waitFor("Сервер отклонил версию клиента.")
            failureMode.set(2)
            click("Повторить")
            enter("Номер телефона", "+12025550101", "Получить код")
            waitFor("Ошибка формата или лимитов протокола.")
            failureMode.set(3)
            click("Повторить")
            enter("Номер телефона", "+12025550101", "Получить код")
            waitFor("Транспортное соединение недоступно или прервано.")
            NetDiagnostics.write("FIXTURE END")
            output.putString("stream", "\nPASS phone, SMS, 2FA, Keystore renewal, restore and local reset\n")
            passed = true
        } catch (error: Throwable) {
            output.putString("stream", "\nFAIL ${error.javaClass.simpleName} ${error.message.orEmpty()} ${error.stackTrace.firstOrNull()}\n")
        } finally {
            val last = activity
            if (last != null) runOnMainSync { last.finish() }
            ChatsViewModel.testRepository = null
            runCatching { storage.clear() }
        }
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED, output)
    }

    private fun verifyCachedClientProfile() {
        val isolatedContext = object : android.content.ContextWrapper(targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("offline-profile-test-" + name, mode)
        }
        val release = isolatedContext.getSharedPreferences("mica-android-release", 0)
        val installation = isolatedContext.getSharedPreferences("mica-installation", 0)
        val previousProvider = MicaApplication.versionProvider
        try {
            check(release.edit().putString("version", "90.0.1").commit())
            AndroidVersionProvider(isolatedContext)
            val profile = installationProfile(isolatedContext).userAgent(web = false).fields
            check(profile["appVersion"] == Value.Text("90.0.1"))
            check(profile["buildNumber"] == Value.Integer(216.toBigInteger()))
            check(profile["deviceType"] == Value.Text("DESKTOP"))
            check(profile["deviceName"] == Value.Text("Mimp"))
            check(targetContext.getString(R.string.app_name) == MicaApplication.NAME)
            NetDiagnostics.write("FIXTURE CACHED PROFILE OK")
        } finally {
            setMaxVersionProvider(previousProvider)
            release.edit().clear().commit()
            installation.edit().clear().commit()
        }
    }

    private fun launch() = startActivitySync(Intent(targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun capture(name: String, title: String) {
        waitFor(title)
        val file = File(targetContext.cacheDir, "stage52-$name.png")
        val screenshot = checkNotNull(uiAutomation.takeScreenshot())
        file.outputStream().use { check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        screenshot.recycle()
    }

    private fun enter(label: String, text: String, button: String) {
        waitFor(label)
        val input = waitFor(label, editable = true)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        check(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { "Cannot enter test input: $label" }
        click(button)
    }

    private fun click(label: String) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var node: AccessibilityNodeInfo? = waitFor(label)
            while (node != null && !node.isClickable) node = node.parent
            if (node?.isEnabled == true && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Cannot click $label")
    }

    private fun waitFor(label: String, editable: Boolean = false): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 12_000
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (editable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return node
            if (!editable && (node.text?.toString() == label || node.contentDescription?.toString() == label)) return node
            for (index in 0 until node.childCount) find(node.getChild(index))?.let { return it }
            return null
        }
        do {
            find(uiAutomation.rootInActiveWindow)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Missing fixture UI: $label")
    }
}

private class FixtureWire(private val operations: MutableList<Int>, private val failureMode: Int) : WireTransport {
    private lateinit var listener: TransportListener
    override fun connect(listener: TransportListener) {
        if (failureMode == 3) throw NetworkFailure(NetworkProblem.TCP)
        this.listener = listener
    }
    override fun send(bytes: ByteArray): CompletableFuture<Unit> {
        val request = PacketCodec.decode(bytes)
        operations += request.opcode
        if (request.opcode == 17 && failureMode != 0) {
            if (failureMode == 2) listener.binary(byteArrayOf(0))
            else {
                val rejection = LocalContract.fields("error" to Value.Text("client.unsupported-version"),
                    "message" to Value.Text("fixture-private-payload-marker"))
                listener.binary(PacketCodec.encode(request.copy(command = 3, body = rejection)))
            }
            return CompletableFuture.completedFuture(Unit)
        }
        val body = when (request.opcode) {
            6 -> LocalContract.fields()
            17 -> LocalContract.fields("token" to Value.Text("synthetic-challenge"))
            18 -> LocalContract.fields("passwordChallenge" to LocalContract.fields("trackId" to Value.Text("synthetic-track")))
            115 -> LocalContract.fields("tokenAttrs" to LocalContract.fields("LOGIN" to
                LocalContract.fields("token" to Value.Text("synthetic-login"))))
            19 -> LocalContract.fields(
                "token" to Value.Text("synthetic-renewed"),
                "chats" to Value.Array(listOf(LocalContract.fields(
                    "id" to Value.Integer(1.toBigInteger()), "title" to Value.Text("Избранное")
                )))
            )
            else -> error("Unexpected fixture opcode")
        }
        listener.binary(PacketCodec.encode(request.copy(command = 1, body = body)))
        return CompletableFuture.completedFuture(Unit)
    }
    override fun ping(): CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    override fun abort(problem: NetworkProblem) = Unit
    override fun close() = Unit
}
