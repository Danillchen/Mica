package mica.network

import mica.protocol.*
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.*
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

private fun serverContext(directory: Path, certificate: String): SSLContext {
    val password = "changeit".toCharArray()
    val key = KeyStore.getInstance("PKCS12")
    Files.newInputStream(directory.resolve("$certificate.p12")).use { key.load(it, password) }
    val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    manager.init(key, password)
    return SSLContext.getInstance("TLS").apply { init(manager.keyManagers, null, null) }
}

internal fun peer(
    directory: Path,
    certificate: String = "server",
    script: (SSLSocket) -> Unit,
    client: (Int) -> Unit
) {
    val context = serverContext(directory, certificate)
    val bound = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    context.serverSocketFactory.createServerSocket(0, 8, bound).use { server ->
        server.soTimeout = 3000
        val worker = Executors.newSingleThreadExecutor()
        val future = worker.submit {
            (server.accept() as SSLSocket).use { socket ->
                socket.soTimeout = 3000
                script(socket)
            }
        }
        try {
            client(server.localPort)
            future.get(4, TimeUnit.SECONDS)
        } finally {
            server.close()
            worker.shutdownNow()
        }
    }
}

private fun SSLSocket.packet(): Packet {
    val input = DataInputStream(inputStream)
    val header = ByteArray(Limits.HEADER)
    input.readFully(header)
    val size = PacketCodec.payloadLength(header)
    val bytes = header.copyOf(Limits.HEADER + size)
    input.readFully(bytes, Limits.HEADER, size)
    return PacketCodec.decode(bytes)
}

private fun SSLSocket.reply(request: Packet, body: Value = LocalContract.fields()) {
    val bytes = PacketCodec.encode(request.copy(command = 1, body = body))
    outputStream.write(bytes)
    outputStream.flush()
}

private fun expect(problem: NetworkProblem, action: () -> Unit) {
    val failure = runCatching(action).exceptionOrNull()
    check((failure as? NetworkFailure)?.problem == problem) { "Expected $problem" }
}

fun main(args: Array<String>) {
    checkVersionProvider()
    checkChatList()
    checkChatSync()
    checkChatHistory()
    checkChatSend()
    checkChatLive()
    checkChatRead()
    checkConnectionHealth()
    val fixturePath = Path.of("device-profile.loopback.properties")
    check(runCatching { DeviceProfile.load(fixturePath) }.isFailure)
    val fixtureProfile = DeviceProfile.load(fixturePath, localFixture = true)
    val expectedOpening = compareKolibriSessionInit(fixtureProfile)
    val profileDirectory = Files.createTempDirectory("mica-profile-test")
    val profilePath = profileDirectory.resolve("device-profile.properties")
    try {
        val first = DeviceProfile.load(profilePath)
        val second = DeviceProfile.load(profilePath)
        check(first == second)
        Files.writeString(profilePath, Files.readString(profilePath).replace("1280x720", "1920x1080"))
        val edited = DeviceProfile.load(profilePath)
        check(edited.screen == "1920x1080" && edited.installationId == first.installationId)
        val request = MaxMobileContract(edited).openingBody()
        check(request.fields.keys == setOf("deviceId", "mt_instanceid", "clientSessionId", "userAgent"))
        check(request.fields["userAgent"] == LocalContract.fields(
            "deviceName" to Value.Text("Mica"), "appVersion" to Value.Text(MaxClientCompatibility.ADVERTISED_APP_VERSION),
            "buildNumber" to Value.Integer(216.toBigInteger()), "locale" to Value.Text("ru"),
            "timezone" to Value.Text("UTC"), "screen" to Value.Text("1920x1080"),
            "deviceLocale" to Value.Text("ru"), "deviceType" to Value.Text("DESKTOP")
        ))
        check(MaxWebContract(edited).openingBody().fields["deviceId"] == request.fields["deviceId"])
        val packet = Packet(10, 0, 1, 6, request)
        check(PacketCodec.decode(PacketCodec.encode(packet)) == packet)
        // Synthetic compatibility data: serialization only, no MAX connection.
        val synthetic = ClientVersion("99.0.1", 1234)
        val selected = DeviceProfile.load(profilePath, compatibility = synthetic)
        val selectedBody = MaxMobileContract(selected).openingBody()
        val serialized = PacketCodec.decode(PacketCodec.encode(packet.copy(body = selectedBody)))
        val agent = (serialized.body as Value.Object).fields["userAgent"] as Value.Object
        check(agent.fields["appVersion"] == Value.Text(synthetic.appVersion))
        check(agent.fields["buildNumber"] == Value.Integer(synthetic.buildNumber.toBigInteger()))
        check(selected.installationId == edited.installationId && selected.instanceId == edited.instanceId)
        check(MicaApplication.VERSION == "26.42.0" && MicaApplication.BUILD == 216)
        val defaultProvider = MicaApplication.versionProvider
        try {
            var observedVersion = "90.0.1"
            setMaxVersionProvider { observedVersion }
            check(MicaApplication.VERSION == "90.0.1")
            observedVersion = "90.0.2"
            check(MicaApplication.VERSION == "90.0.2" && MicaApplication.BUILD == 216)
        } finally {
            setMaxVersionProvider(defaultProvider)
        }
    } finally {
        Files.deleteIfExists(profilePath)
        Files.deleteIfExists(profileDirectory)
    }
    val contract = MaxMobileContract()
    fun reply(command: Int, body: Value) = Packet(10, command, 1, 6, body)
    fun rejected(command: Int, body: Value): NetworkFailure {
        return runCatching { contract.isOpenReply(reply(command, body)) }.exceptionOrNull() as NetworkFailure
    }
    check(contract.isOpenReply(reply(1, LocalContract.fields())))
    check(rejected(2, Value.Nil).sessionReply?.kind == SessionReplyKind.NOT_FOUND)
    check(rejected(3, LocalContract.fields("error" to Value.Text("opaque-private-marker"))).sessionReply?.summary() == "SERVER_ERROR body=MAP error=TEXT messagePresent=false")
    check(rejected(1, LocalContract.fields("error" to Value.Nil)).problem == NetworkProblem.FORMAT)
    check(rejected(1, LocalContract.fields("error" to Value.Text("APP_ID_REQUIRED"))).sessionReply?.summary() ==
        "ERROR_IN_SUCCESS APP_ID_REQUIRED body=MAP error=SYMBOLIC messagePresent=false")
    check(rejected(3, LocalContract.fields("message" to Value.Text("FAIL_LOGIN_TOKEN"))).sessionReply?.summary() ==
        "SERVER_ERROR FAIL_LOGIN_TOKEN body=MAP error=ABSENT messagePresent=true")
    val unknown = rejected(3, LocalContract.fields("error" to Value.Text("profile.fields.missing"),
        "message" to Value.Text("private payload 123456"))).sessionReply!!
    check("cmd=3 opcode=6 code=profile.fields.missing message=private payload [hidden] additionalFields=0" in unknown.terminalSummary())
    val safeMessage = rejected(3, LocalContract.fields("message" to Value.Text("Invalid payload"),
        "private-extra" to Value.Text("secret-marker"))).sessionReply!!
    check("message=Invalid payload additionalFields=1" in safeMessage.terminalSummary())
    check("private-extra" !in safeMessage.terminalSummary() && "secret-marker" !in safeMessage.terminalSummary())
    check("profile.fields.missing" !in unknown.summary() && "123456" !in unknown.terminalSummary())
    check(rejected(3, LocalContract.fields("error" to Value.Text("https://example.com/secret")))
        .sessionReply?.terminalCode == null)
    check(terminalText("missing osVersion\u001b token=secret-code") == "missing osVersion\\u001b [hidden]")
    check(sessionExtra("field", Value.Text("deviceType")) == "field (Text) = deviceType")
    println("PASS sessionInit reply classification and disclosure allowlist")
    val directory = Path.of(args.single())
    val trust = loopbackTrust(directory.resolve("trust.p12"))
    checkSessionStorage(directory, trust)
    check(Launch.parse(arrayOf("--mobile")) == Launch.Mobile(false))
    check(Launch.parse(arrayOf("--mobile", "--confirm-launch")) == Launch.Mobile(true))
    check(runCatching { MobileTarget.real(false) }.isFailure)
    println("PASS explicit mobile mode and launch confirmation")

    peer(directory, script = { socket ->
        val opening = socket.packet()
        check(opening.opcode == 6 && opening.sequence == 1)
        val body = opening.body as Value.Object
        check(body.fields.keys == setOf("deviceId", "clientSessionId", "mt_instanceid", "userAgent"))
        check(body == expectedOpening)
        val response = PacketCodec.encode(opening.copy(command = 1, body = LocalContract.fields()))
        for (byte in response) {
            socket.outputStream.write(byte.toInt())
            socket.outputStream.flush()
        }
        val first = socket.packet()
        val second = socket.packet()
        socket.outputStream.write(PacketCodec.encode(second.copy(command = 1)) +
            PacketCodec.encode(Packet(10, 0, 0, 99, Value.Nil)) +
            PacketCodec.encode(first.copy(command = 1)))
        socket.outputStream.flush()
        check(socket.inputStream.read() == -1)
    }, client = { port ->
        Network(MobileTls(MobileTarget.local(port, trust)), ProtocolLog {}, MaxMobileContract(fixtureProfile)).use { net ->
            net.start()
            val first = net.request(41)
            val second = net.request(42)
            check(second.get(2, TimeUnit.SECONDS).opcode == 42)
            check(first.get(2, TimeUnit.SECONDS).opcode == 41)
            check(net.pollEvent()?.opcode == 99)
        }
    })
    println("PASS TCP/TLS + fragmented and coalesced packets, correlation, events and close")

    peer(directory, script = { socket ->
        val opening = socket.packet()
        socket.outputStream.write(PacketCodec.encode(opening.copy(command = 3, body = LocalContract.fields())))
        socket.outputStream.flush()
    }, client = { port ->
        Network(MobileTls(MobileTarget.local(port, trust)), ProtocolLog {}, MaxMobileContract(fixtureProfile)).use { net ->
            expect(NetworkProblem.APPLICATION_REJECTED) { net.start() }
        }
    })
    println("PASS session rejection survives immediate peer close")

    for ((label, problem, bytes) in listOf(
        Triple("oversize", NetworkProblem.SIZE, ByteArray(10).apply { this[7] = 0x01; this[9] = 0x01 }),
        Triple("compressed", NetworkProblem.COMPRESSION, ByteArray(10).apply { this[6] = 1 }),
        Triple("partial", NetworkProblem.TIMEOUT, byteArrayOf(10, 1)),
        Triple("truncated", NetworkProblem.FORMAT, byteArrayOf(10, 1, 0))
    )) {
        peer(directory, script = { socket ->
            socket.reply(socket.packet())
            socket.packet()
            socket.outputStream.write(bytes)
            socket.outputStream.flush()
            if (label != "truncated") check(socket.inputStream.read() == -1)
        }, client = { port ->
            Network(MobileTls(MobileTarget.local(port, trust), timeoutMs = 550), ProtocolLog {}, MaxMobileContract(fixtureProfile)).use { net ->
                net.start()
                val result = net.request(41, timeoutMs = 2000)
                check(runCatching { result.get(3, TimeUnit.SECONDS) }.isFailure)
                check(net.failure == problem)
            }
        })
        println("PASS bounded header handling: $label")
    }

    for (certificate in listOf("other", "wrong-name")) {
        peer(directory, certificate, script = { socket ->
            check(runCatching { socket.startHandshake() }.isFailure)
        }, client = { port ->
            Network(MobileTls(MobileTarget.local(port, trust)), ProtocolLog {}, MaxMobileContract()).use {
                expect(NetworkProblem.TLS) { it.start() }
            }
        })
    }
    println("PASS certificate trust and endpoint identification")

    fun response(vararg values: Pair<String, Value>, command: Int = 1) =
        Packet(10, command, 0, 0, LocalContract.fields(*values))
    val login = Value.Object(mapOf("LOGIN" to Value.Object(mapOf("token" to Value.Text("synthetic-login-marker")))))
    fun authCase(checkResponse: Packet, expected: PhoneResult, password: Boolean = false) {
        val number = "+12025550101".toCharArray() // Reserved fictional number; no network in this test.
        val code = "000000".toCharArray()
        val secret = "synthetic-password".toCharArray()
        val operations = mutableListOf<Int>()
        val flow = PhoneAuthorization { request ->
            operations.add(request.opcode)
            when (request.opcode) {
                17 -> {
                    check((request.body as Value.Object).fields.keys == setOf("phone", "type", "language"))
                    response("token" to Value.Text("synthetic-temporary-marker"))
                }
                18 -> checkResponse
                115 -> response("tokenAttrs" to login)
                else -> error("Unexpected request")
            }
        }
        check(flow.login({ kind ->
            when (kind) {
                PhoneInput.NUMBER -> number
                PhoneInput.CODE -> code
                PhoneInput.PASSWORD -> { check(password); secret }
            }
        }) == expected)
        check(operations == if (password) listOf(17, 18, 115) else listOf(17, 18))
        check(number.all { it == '\u0000' } && code.all { it == '\u0000' })
        if (password) check(secret.all { it == '\u0000' })
    }
    authCase(response("tokenAttrs" to login), PhoneResult.AUTHORIZED)
    authCase(response("error" to Value.Text("INVALID_CODE"), command = 3), PhoneResult.INVALID_CODE)
    authCase(response("error" to Value.Text("CODE_EXPIRED"), command = 3), PhoneResult.EXPIRED)
    authCase(response("error" to Value.Text("APP_ID_REQUIRED"), command = 3), PhoneResult.ACCESS_REQUIRED)
    authCase(response("error" to Value.Text("unmapped"), command = 3), PhoneResult.DENIED)
    authCase(response("passwordChallenge" to LocalContract.fields("trackId" to Value.Text("synthetic-track"))),
        PhoneResult.AUTHORIZED, password = true)
    authCase(response("tokenAttrs" to LocalContract.fields("REGISTER" to LocalContract.fields("token" to Value.Text("synthetic")))),
        PhoneResult.REGISTRATION_REQUIRED)
    println("PASS phone model: login, bad code, expiry, admission, denial, password, no registration or resend")

    val logs = CopyOnWriteArrayList<LogEntry>()
    peer(directory, script = { socket ->
        socket.reply(socket.packet())
        socket.reply(socket.packet(), LocalContract.fields("token" to Value.Text("synthetic-temporary-marker")))
        socket.reply(socket.packet(), LocalContract.fields("tokenAttrs" to login))
        check(socket.inputStream.read() == -1)
    }, client = { port ->
        Network(MobileTls(MobileTarget.local(port, trust)), ProtocolLog { logs.add(it) }, MaxMobileContract()).use { net ->
            net.start()
            val flow = PhoneAuthorization { request -> net.request(request.opcode, request.body).get(2, TimeUnit.SECONDS) }
            check(flow.login({ input -> if (input == PhoneInput.NUMBER) "+12025550101".toCharArray() else "000000".toCharArray() }) ==
                PhoneResult.AUTHORIZED)
        }
    })
    check(logs.map { it.opcode } == listOf(6, 17, 18))
    check(logs.none { "marker" in it.toString() || "+12025550101" in it.toString() })
    println("PASS integrated phone mode, metadata-only journal and close without synchronization")
}

// Generated by the original build_handshake_payload and rmpv serializer at 7ffa90e.
private fun compareKolibriSessionInit(profile: DeviceProfile): Value.Object {
    val hex = "84ad6d745f696e7374616e63656964d92430303030303030302d303030302d343030302d383030302d303030303030303030303032a9757365724167656e748baa64657669636554797065a7414e44524f4944aa61707056657273696f6ea6302e322e3136a96f7356657273696f6eaa416e64726f6964203134a874696d657a6f6e65a3555443a673637265656eb77878686470692034323064706920313038307832343030ae7075736844657669636554797065a347434da66c6f63616c65a27275aa6465766963654e616d65ae476f6f676c6520506978656c2038ac6465766963654c6f63616c65a27275a461726368a961726d36342d763861ab6275696c644e756d626572ccd8af636c69656e7453657373696f6e4964cd0201a86465766963654964d92430303030303030302d303030302d343030302d383030302d303030303030303030303031"
    val body = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val referenceHeader = java.nio.ByteBuffer.allocate(10)
        .put(byteArrayOf(10, 0, 0, 1, 0, 6)).putInt(body.size).array()
    val reference = PacketCodec.decode(referenceHeader + body)
    val contract = MaxMobileContract(profile)
    val mica = Packet(contract.version, contract.requestCommand, contract.firstSequence,
        contract.openOpcode, contract.openingBody())
    val wire = PacketCodec.encode(mica)
    check(wire.copyOf(6).contentEquals(referenceHeader.copyOf(6)))
    val referenceFields = (reference.body as Value.Object).fields
    val micaFields = (PacketCodec.decode(wire).body as Value.Object).fields
    check(referenceFields - "userAgent" == micaFields - "userAgent")
    val referenceAgent = (referenceFields.getValue("userAgent") as Value.Object).fields
    val micaAgent = (micaFields.getValue("userAgent") as Value.Object).fields
    check(referenceAgent == micaAgent)
    println("PASS Kolibri reference sessionInit full values and types")
    return Value.Object(referenceFields)
}

private fun checkVersionProvider() {
    val directory = Files.createTempDirectory("mica-version-check")
    val cache = directory.resolve("release.properties")
    try {
        val deb = MaxVersionProvider(cache) {
            ("Package: max\nArchitecture: amd64\nVersion: 26.2.0\n\n" +
                "Package: other\nArchitecture: amd64\nVersion: 99.0.0\n\n" +
                "Package: max\nArchitecture: amd64\nVersion: 26.42.0\n").byteInputStream()
        }
        check(deb.check()?.version == "26.42.0")
        val persisted = Files.readString(cache)
        check("platform=DESKTOP" in persisted && "observedVersion=26.42.0" in persisted)
        check("confirmedMicaVersion" !in persisted && "buildNumber" !in persisted)
        check(MaxClientCompatibility.desktopPhoneVersion() == null)
        val unavailable = MaxVersionProvider(cache) { throw java.io.IOException("offline") }
        val fallback = checkNotNull(unavailable.refresh())
        check(fallback.fromCache && fallback.release.version == "26.42.0")
        check(unavailable.check() == null)
        check(Files.readString(cache) == persisted)
        // Observation files are not a source of confirmed client compatibility.
        Files.writeString(cache, persisted + "confirmedMicaVersion=99.0.1\nconfirmedMicaBuildNumber=1234\n")
        check(unavailable.refresh()?.fromCache == true)
        check(MaxClientCompatibility.desktopPhoneVersion() == null)
        Files.writeString(cache, persisted.replace("platform=DESKTOP", "platform=ANDROID"))
        check(unavailable.refresh() == null)
        Files.writeString(cache, persisted)
        val primary = "repodata/" + "a".repeat(64) + "-primary.xml.gz"
        val compressed = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(compressed).use {
            it.write("""<metadata><package><name>max</name><arch>x86_64</arch><version ver="26.41.1" rel="1"/></package></metadata>""".toByteArray())
        }
        val rpm = MaxVersionProvider(cache) { uri ->
            when {
                uri.path.endsWith("/Packages") -> throw java.io.IOException("fixture fallback")
                uri.path.endsWith("/repomd.xml") ->
                    """<repomd><data type="primary"><location href="$primary"/></data></repomd>""".byteInputStream()
                uri.path.endsWith(primary) -> compressed.toByteArray().inputStream()
                else -> error("Unexpected test destination")
            }
        }
        check(rpm.check()?.version == "26.41.1")
        check("observedVersion=26.41.1" in Files.readString(cache))
        println("PASS release metadata DEB, RPM fallback and independent cache")
    } finally {
        Files.deleteIfExists(cache)
        Files.deleteIfExists(directory)
    }
}

private fun checkSessionStorage(directory: Path, trust: SSLContext) {
    val home = Files.createTempDirectory("mica-session-fixture")
    val oldHome = System.getProperty("user.home")
    val file = home.resolve(".mica").resolve("session.token")
    try {
        // SessionStore resolves its path on first use in this isolated test JVM.
        System.setProperty("user.home", home.toString())
        check(SessionStore.load() == null)
        SessionStore.save("fixture-original")
        check(SessionStore.load() == "fixture-original")
        peer(directory, script = { socket ->
            socket.reply(socket.packet())
            val login = socket.packet()
            check(login.opcode == 19)
            check(login.body == LocalContract.fields(
                "token" to Value.Text("fixture-original"),
                "interactive" to Value.Bool(true),
                "presenceSync" to Value.Integer((-1).toBigInteger())
            ))
            socket.reply(login, LocalContract.fields("token" to Value.Text("fixture-renewed")))
            check(socket.inputStream.read() == -1)
        }, client = { port ->
            Network(MobileTls(MobileTarget.local(port, trust)), ProtocolLog {}, MaxMobileContract()).use {
                it.start()
                check(SessionStore.restore(it, "fixture-original"))
            }
        })
        check(SessionStore.load() == "fixture-renewed")
        println("PASS isolated session storage, LOGIN and refreshed token")
    } finally {
        System.setProperty("user.home", oldHome)
        Files.deleteIfExists(file)
        Files.deleteIfExists(file.parent)
        Files.deleteIfExists(home)
    }
}
