package mica.network

import mica.protocol.Value
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.FileAlreadyExistsException
import java.util.UUID
import java.util.Properties

internal object MicaApplication {
    const val NAME = "Mica"
    const val BUILD = 216

    var versionProvider: () -> String = { "26.42.0" }

    val VERSION: String
        get() = versionProvider()
}

fun setMaxVersionProvider(provider: () -> String) {
    MicaApplication.versionProvider = provider
}

internal data class ClientVersion(val appVersion: String, val buildNumber: Int) {
    init {
        require(appVersion.matches(Regex("[0-9]{1,5}(?:\\.[0-9]{1,5}){2}")))
        require(buildNumber > 0)
    }
}

internal object MaxClientCompatibility {
    const val WIRE_VERSION = 10

    // This pair is known only to open sessionInit, not to authorize a user.
    const val ADVERTISED_APP_VERSION = "26.42.0"
    const val ADVERTISED_BUILD_NUMBER = 216
    val SESSION_ONLY = ClientVersion(ADVERTISED_APP_VERSION, ADVERTISED_BUILD_NUMBER)

    // Populate only with a supported DESKTOP pair for this implementation.
    // Public package release metadata is not evidence of protocol compatibility.
    private val confirmedDesktopPhone: ClientVersion? = null
    fun desktopPhoneVersion(): ClientVersion? = confirmedDesktopPhone
}

internal data class DeviceProfile(
    val installationId: UUID = UUID.randomUUID(),
    val instanceId: UUID = UUID.randomUUID(),
    val screen: String = "1280x720",
    val language: String = "ru",
    val timezone: String = "UTC",
    val deviceLocale: String = language,
    val mobileClientType: String? = "DESKTOP",
    val pushDeviceType: String? = null,
    val osVersion: String? = null,
    val architecture: String? = null,
    private val fixedSessionId: Int? = null,
    private val deviceName: String = MicaApplication.NAME,
    private val appVersion: String = MaxClientCompatibility.ADVERTISED_APP_VERSION,
    private val buildNumber: Int = MaxClientCompatibility.ADVERTISED_BUILD_NUMBER
) {
    init {
        require(screen.matches(Regex("(?:(?:ldpi|mdpi|tvdpi|hdpi|xhdpi|xxhdpi|xxxhdpi|[1-9][0-9]{1,3}dpi) [1-9][0-9]{1,3}dpi )?[1-9][0-9]{1,3}x[1-9][0-9]{1,3}")))
        require(listOf(language, deviceLocale).all { it.matches(Regex("[a-z]{2,3}(-[A-Z]{2})?")) })
        require((fixedSessionId ?: 1) > 0 && buildNumber > 0)
        require(runCatching { java.time.ZoneId.of(timezone) }.isSuccess)
    }

    val clientSessionId = fixedSessionId ?: java.util.concurrent.ThreadLocalRandom.current().nextInt(1, Int.MAX_VALUE)

    fun userAgent(web: Boolean = true): Value.Object = Value.Object(buildMap {
        put("deviceName", Value.Text(deviceName))
        put("appVersion", Value.Text(appVersion))
        put("buildNumber", Value.Integer(buildNumber.toBigInteger()))
        put("locale", Value.Text(language))
        put("timezone", Value.Text(timezone))
        put("screen", Value.Text(screen))
        if (web) {
            put("deviceType", Value.Text("WEB"))
        } else {
            put("deviceLocale", Value.Text(deviceLocale))
            osVersion?.let { put("osVersion", Value.Text(it)) }
            architecture?.let { put("arch", Value.Text(it)) }
            mobileClientType?.let { put("deviceType", Value.Text(it)) }
            pushDeviceType?.let { put("pushDeviceType", Value.Text(it)) }
        }
    })

    companion object {
        fun installed(compatibility: ClientVersion = MaxClientCompatibility.SESSION_ONLY): DeviceProfile =
            load(java.nio.file.Paths.get(System.getProperty("user.home"), ".mica", "device-profile.properties"), compatibility = compatibility)

        fun load(file: Path, localFixture: Boolean = false,
                 compatibility: ClientVersion = MaxClientCompatibility.SESSION_ONLY): DeviceProfile {
            if (!Files.exists(file)) {
                Files.createDirectories(file.toAbsolutePath().parent)
                val profile = DeviceProfile()
                val temporary = Files.createTempFile(file.toAbsolutePath().parent, "device-profile-", ".tmp")
                try {
                    Files.write(temporary, ("""
                        installationId=${profile.installationId}
                        instanceId=${profile.instanceId}
                        screen=${profile.screen}
                        language=${profile.language}
                        timezone=${profile.timezone}
                        deviceLocale=${profile.deviceLocale}
                    """.trimIndent() + "\n").toByteArray(Charsets.UTF_8))
                    try {
                        Files.move(temporary, file)
                    } catch (_: FileAlreadyExistsException) {
                        // An overlapping launch already published its profile.
                    }
                } finally {
                    Files.deleteIfExists(temporary)
                }
            }
            val values = Properties().apply { Files.newBufferedReader(file).use { load(it) } }
            require(localFixture == (values.getProperty("scope") == "loopback"))
            fun optional(key: String) = values.getProperty(key)?.takeIf { it.isNotBlank() }
            return DeviceProfile(
                UUID.fromString(values.getProperty("installationId")),
                UUID.fromString(values.getProperty("instanceId")),
                values.getProperty("screen"),
                values.getProperty("language"),
                values.getProperty("timezone"),
                values.getProperty("deviceLocale", values.getProperty("language")),
                mobileClientType = if (localFixture) optional("deviceType") else "DESKTOP",
                pushDeviceType = if (localFixture) optional("pushDeviceType") else null,
                osVersion = optional("osVersion"),
                architecture = optional("arch"),
                fixedSessionId = if (localFixture) values.getProperty("clientSessionId").toInt() else null,
                deviceName = if (localFixture) values.getProperty("deviceName") else MicaApplication.NAME,
                appVersion = if (localFixture) values.getProperty("appVersion") else compatibility.appVersion,
                buildNumber = if (localFixture) values.getProperty("buildNumber").toInt() else compatibility.buildNumber
            )
        }
    }
}
