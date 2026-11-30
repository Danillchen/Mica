package mica.network

import mica.protocol.Value
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.FileAlreadyExistsException
import java.util.UUID
import java.util.Properties

internal object MicaApplication {
    const val NAME = "Mica"
    const val VERSION = "0.2.16"
    const val BUILD = 216
}

internal object MaxSessionProtocol {
    const val VERSION = 10
}

internal data class DeviceProfile(
    val installationId: UUID = UUID.randomUUID(),
    val instanceId: UUID = UUID.randomUUID(),
    val screen: String = "1280x720",
    val language: String = "ru",
    val timezone: String = "UTC",
    val deviceLocale: String = language,
    val mobileClientType: String? = null,
    val pushDeviceType: String? = null
) {
    init {
        require(screen.matches(Regex("[1-9][0-9]{1,3}x[1-9][0-9]{1,3}")))
        require(listOf(language, deviceLocale).all { it.matches(Regex("[a-z]{2,3}(-[A-Z]{2})?")) })
        // This build has no confirmed MAX type for its JVM client and no push provider.
        require(mobileClientType == null && pushDeviceType == null)
        require(runCatching { java.time.ZoneId.of(timezone) }.isSuccess)
    }

    fun userAgent(web: Boolean): Value.Object = Value.Object(buildMap {
        put("deviceName", Value.Text(MicaApplication.NAME))
        put("appVersion", Value.Text(MicaApplication.VERSION))
        put("buildNumber", Value.Integer(MicaApplication.BUILD.toBigInteger()))
        put("locale", Value.Text(language))
        put("timezone", Value.Text(timezone))
        put("screen", Value.Text(screen))
        if (web) {
            put("deviceType", Value.Text("WEB"))
        } else {
            put("deviceLocale", Value.Text(deviceLocale))
            put("osVersion", Value.Text(runtimeOsVersion()))
            put("arch", Value.Text(System.getProperty("os.arch")))
            mobileClientType?.let { put("deviceType", Value.Text(it)) }
            pushDeviceType?.let { put("pushDeviceType", Value.Text(it)) }
        }
    })

    private fun runtimeOsVersion() =
        listOf(System.getProperty("os.name"), System.getProperty("os.version")).joinToString(" ")

    companion object {
        fun installed(): DeviceProfile = load(Path.of(System.getProperty("user.home"), ".mica", "device-profile.properties"))

        fun load(file: Path): DeviceProfile {
            if (!Files.exists(file)) {
                Files.createDirectories(file.toAbsolutePath().parent)
                val profile = DeviceProfile()
                val temporary = Files.createTempFile(file.toAbsolutePath().parent, "device-profile-", ".tmp")
                try {
                    Files.writeString(temporary, """
                        installationId=${profile.installationId}
                        instanceId=${profile.instanceId}
                        screen=${profile.screen}
                        language=${profile.language}
                        timezone=${profile.timezone}
                        deviceLocale=${profile.deviceLocale}
                    """.trimIndent() + "\n")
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
            return DeviceProfile(
                UUID.fromString(values.getProperty("installationId")),
                UUID.fromString(values.getProperty("instanceId")),
                values.getProperty("screen"),
                values.getProperty("language"),
                values.getProperty("timezone"),
                values.getProperty("deviceLocale", values.getProperty("language"))
            )
        }
    }
}
