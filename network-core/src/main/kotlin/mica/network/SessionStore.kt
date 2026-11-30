package mica.network

import mica.protocol.Value
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.util.concurrent.TimeUnit

internal object SessionStore {
    private val file = Path.of(
        System.getProperty("user.home"),
        ".mica",
        "session.token"
    )

    fun load(): String? {
        if (Files.notExists(file)) return null
        require(Files.size(file) in 1..16384)
        return Files.readString(file).also {
            require(it.isNotBlank())
        }
    }

    fun save(token: String) {
        require(token.isNotBlank())
        Files.createDirectories(file.parent)

        val temp = Files.createTempFile(
            file.parent, "session-", ".tmp"
        )

        try {
            Files.writeString(temp, token)

            try {
                Files.move(
                    temp, file,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    temp, file,
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    fun restore(network: Network, token: String, onRestored: (Value.Object) -> Unit = {}): Boolean {
        val reply = network.request(
            19,
            LocalContract.fields(
                "token" to Value.Text(token),
                "interactive" to Value.Bool(true),
                "presenceSync" to Value.Integer((-1).toBigInteger())
            ),
            10000
        ).get(11, TimeUnit.SECONDS)

        val body = reply.body as? Value.Object ?: return false

        if (reply.command != 1 ||
            body.fields.containsKey("error") ||
            body.fields.isEmpty()) return false

        val renewed = (body.fields["token"] as? Value.Text)?.value

        if (!renewed.isNullOrBlank() && renewed != token) {
            save(renewed)
            println("Session token renewed.")
        }

        onRestored(body)
        return true
    }
}
