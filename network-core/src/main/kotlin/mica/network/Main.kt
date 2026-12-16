package mica.network

import mica.protocol.ProtocolLog
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

fun loopbackTrust(path: Path): SSLContext {
    val keys = KeyStore.getInstance("PKCS12")
    Files.newInputStream(path).use { keys.load(it, "changeit".toCharArray()) }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
    trust.init(keys)
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
}

fun main(args: Array<String>) {
    val launch = when (val mode = Launch.parse(args)) {
        null -> {
            println("Usage: mica.network.MainKt --local <loopback-port> <test-truststore.p12> | --real [--confirm-launch] | --mobile [--confirm-launch]")
            kotlin.system.exitProcess(2)
        }
        is Launch.Real -> mode
        is Launch.Mobile -> runMobile(mode.launchConfirmed, mode.kolibri)
        is Launch.Local -> mode
    }
    if (launch is Launch.Real && !launch.launchConfirmed) {
        println("No connection attempted. Use --real --confirm-launch only when ready for one trial.")
        kotlin.system.exitProcess(3)
    }
    if (launch is Launch.Real && GraphicsEnvironment.isHeadless()) {
        println("No connection attempted. QR authorization requires a graphical desktop.")
        kotlin.system.exitProcess(3)
    }
    val log = ProtocolLog { println(it) }
    val result = runCatching {
        val network = when (launch) {
            is Launch.Mobile -> error("Mobile mode is handled separately")
            is Launch.Local -> Network(LoopbackWss(loopbackTrust(launch.truststore), launch.port), log)
            is Launch.Real -> {
                println(FirstRealLogin.permissionNotice)
                Network(JdkWss(FirstRealLogin.target(FirstRealLogin.endpoint, launch.launchConfirmed), 10_000),
                    log, MaxWebContract(DeviceProfile.installed()))
            }
        }
        QrSession(network, if (launch is Launch.Real) 60_000 else 5000).use { session ->
            val runtime = Runtime.getRuntime()
            val cancel = Thread({ session.close() }, "mica-console-cancel")
            runtime.addShutdownHook(cancel)
            try {
                try {
                    network.start()
                } catch (error: NetworkFailure) {
                    if (network.transportEstablished) println("TLS and WSS established; application session failed.")
                    else if (error.problem == NetworkProblem.WEBSOCKET) println("TLS established; WebSocket upgrade rejected.")
                    println("Connection result: ${error.problem}")
                    error.sessionReply?.let { println("Session reply: " + it.summary()) }
                    error.httpStatus?.let { println("WebSocket HTTP status: $it") }
                    throw error
                }
                println("TLS and WSS established; application session opened.")
                if (launch is Launch.Local) network.ping().get(2, TimeUnit.SECONDS)
                val state = QrWindow().use { qr -> session.login {
                    println("QR received.")
                    qr.show(it, session::cancel)
                } }
                println("Authorization result: $state")
                network.failure?.let { println("Connection result: $it") }
                if (state == AuthState.AUTHORIZED) session.logout()
                else check(state == AuthState.CANCELLED)
                check(!session.hasSession())
            } finally {
                runCatching { runtime.removeShutdownHook(cancel) }
            }
        }
    }
    if (result.isFailure) {
        println("Trial stopped.")
        kotlin.system.exitProcess(1)
    }
    println(if (launch is Launch.Local) "Local integrated client completed" else "Trial finished; connection closed.")
}

private fun reportDesktopRelease(provider: MaxVersionProvider) {
    val observed = provider.refresh()
    if (observed == null) {
        println("MAX Desktop release metadata unavailable.")
        return
    }
    val origin = if (observed.fromCache) "cached, checked ${observed.checkedAt}" else "fresh"
    println("MAX Desktop release: ${observed.release.version} ($origin).")
    if (!observed.cacheStored) println("Release metadata could not be cached.")
}

private fun runMobile(confirmed: Boolean, kolibri: Boolean): Nothing {
    var retries = 0
    while (true) {
        val status = runMobileOnce(confirmed, kolibri, retries > 0)
        if (status != ReconnectPolicy.RETRY) kotlin.system.exitProcess(status)
        if (retries >= ReconnectPolicy.MAX_RETRIES) {
            println("RECONNECT.LIMIT; restart ${MicaApplication.NAME} manually.")
            kotlin.system.exitProcess(1)
        }
        retries++
        val delay = ReconnectPolicy.delayMillis(retries)
        println("RECONNECT.WAIT attempt=$retries/${ReconnectPolicy.MAX_RETRIES}; seconds=${delay / 1000}")
        Thread.sleep(delay)
    }
}

private fun runMobileOnce(confirmed: Boolean, kolibri: Boolean, restoreOnly: Boolean): Int {
    if (!confirmed) {
        println("No connection attempted. Use --mobile --confirm-launch only when ready for one trial.")
        kotlin.system.exitProcess(3)
    }
    val console = System.console()
    if (console == null) {
        println("No connection attempted. A local terminal without input redirection is required.")
        kotlin.system.exitProcess(3)
    }
    println(FirstRealLogin.permissionNotice)
    val versionProvider = MaxVersionProvider.installed()
    val compatibility = MaxClientCompatibility.desktopPhoneVersion()
    ?: MaxClientCompatibility.SESSION_ONLY
    println("${MicaApplication.NAME} compatibility: appVersion=${compatibility.appVersion}; buildNumber=${compatibility.buildNumber}")
    val profile = DeviceProfile.installed(compatibility)
    val wire = if (kolibri) null else MobileTls(MobileTarget.real(confirmed))
    val network = if (wire == null) KolibriTransport.network(confirmed, profile = profile)
        else Network(wire, ProtocolLog { println(it) }, MaxMobileContract(profile))
    val hook = Thread({ network.close() }, "mica-mobile-cancel")
    val runtime = Runtime.getRuntime()
    runtime.addShutdownHook(hook)
    var stage = "application session"
    var canRestore = restoreOnly
    val status = try {
        network.start()
        println("TCP and TLS established; application session opened.")
        stage = "phone authorization"
        fun restoreAndOpen(token: String, success: String): Int {
            var snapshot: ChatSnapshot? = null
            var ownId: java.math.BigInteger? = null
            val restored = SessionStore.restore(network, token) { body ->
                ownId = ChatHistory.ownId(body)
                snapshot = ChatSync.complete(network, body)
            }
            if (!restored) {
                println("Session not confirmed. Token retained.")
                return 1
            }
            println(success)
            printChatList(snapshot)
            val health = ConnectionHealth.start(network)
            health.use { ChatHistory.open(network, snapshot, console, ownId) }
            return ConnectionHealth.exitStatus(network, health.result)
        }
        val savedToken = SessionStore.load()
        canRestore = canRestore || savedToken != null

        if (savedToken == null && restoreOnly) {
            println("RECONNECT.NO_SAVED_SESSION; restart manually.")
            1
        } else if (savedToken != null) {
            stage = "session restoration"
            println("Saved session found.")
            restoreAndOpen(savedToken, "Session restored.")
        } else {
            reportDesktopRelease(versionProvider)
            var authorizationStep = "code request"
            val localPhone = System.getenv("MICA_LOCAL_PHONE")?.takeIf { it.matches(Regex("\\+[1-9][0-9]{6,14}")) }
            val flow = PhoneAuthorization { request ->
                stage = "phone authorization: $authorizationStep"
                val reply = network.request(request.opcode, request.body, 10_000).get(11, TimeUnit.SECONDS)
                val fields = (reply.body as? mica.protocol.Value.Object)?.fields
                if (reply.command != 1 || fields == null || fields.containsKey("error")) {
                    val input = (request.body as? mica.protocol.Value.Object)?.fields.orEmpty()
                    val secrets = listOfNotNull(localPhone) + listOf("phone", "token", "verifyCode", "password", "trackId")
                        .mapNotNull { (input[it] as? mica.protocol.Value.Text)?.value }
                    writeTerminalDetails(phoneReplyDetails(reply, secrets))
                    val error = fields?.get("error")
                    val code = (error as? mica.protocol.Value.Text)
                        ?: ((error as? mica.protocol.Value.Object)?.fields?.get("code") as? mica.protocol.Value.Text)
                    if (code?.value == "client.unsupported-version") reportDesktopRelease(versionProvider)
                }
                reply
            }
            val result = flow.login({ input ->
                val prompt = when (input) {
                    PhoneInput.NUMBER -> {
                        if (localPhone != null) {
                            println("Confirm phone number in this console.")
                            return@login if (console.readLine("Send request for %s? Type YES: ", localPhone) == "YES")
                                localPhone.toCharArray() else null
                        }
                        "Phone in international format (hidden): "
                    }
                    PhoneInput.CODE -> {
                        authorizationStep = "code verification"
                        return@login console.readLine("Confirmation code: ")?.toCharArray()
                    }
                    PhoneInput.PASSWORD -> { authorizationStep = "additional password"; "Additional password (hidden): " }
                }
                console.readPassword("%s", prompt)
            }, { println(it) })
            println("Authorization result: $result")
            if (result == PhoneResult.ACCESS_REQUIRED) println("Server reported an explicit access requirement.")
            if (result == PhoneResult.AUTHORIZED) {
                stage = "session storage"
                val token = requireNotNull(flow.sessionToken)
                SessionStore.save(token)
                canRestore = true
                println("Session token saved.")
                stage = "initial synchronization"
                restoreAndOpen(token, "Session established.")
            } else 1
        }
    } catch (error: Exception) {
        val cause = generateSequence<Throwable>(error) { it.cause }.take(12).toList()
        val failure = cause.filterIsInstance<NetworkFailure>().firstOrNull()?.problem ?: network.failure
            ?: if (cause.any { it is java.util.concurrent.TimeoutException ||
                    it is mica.protocol.ExchangeException && it.result == mica.protocol.ExchangeResult.TIMEOUT }) {
                NetworkProblem.TIMEOUT
            } else NetworkProblem.TRANSPORT
        if (wire != null) println("Transport status: TCP=${wire.tcpEstablished}; TLS=${wire.tlsEstablished}")
        cause.filterIsInstance<NetworkFailure>().firstOrNull()?.sessionReply?.let {
            println("Session reply: " + it.summary())
            if (it.terminalCode == "client.unsupported-version") reportDesktopRelease(versionProvider)
        }
        println("Stopped at $stage: $failure")
        val actualNetworkFailure = cause.filterIsInstance<NetworkFailure>().firstOrNull()?.problem ?: network.failure
        val verdict = ConnectionHealth.classifyFailure(actualNetworkFailure, error)
        if (canRestore && verdict == HealthResult.RETRY) ReconnectPolicy.RETRY else 1
    } finally {
        network.close()
        runCatching { runtime.removeShutdownHook(hook) }
    }
    println("Local connection closed.")
    return status
}
