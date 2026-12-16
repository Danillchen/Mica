package mica.android

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object PrivacySettings {

    private const val STORE = "mica-privacy"
    private const val KEY_GHOST_MODE = "ghost_mode"

    private val ghostModeFlow =
        MutableStateFlow(true)

    val ghostMode = ghostModeFlow.asStateFlow()

    private var initialized = false

    @Synchronized
    fun initialize(context: Context) {
        if (initialized) return

        val preferences =
            context.applicationContext.getSharedPreferences(
                STORE,
                Context.MODE_PRIVATE
            )

        ghostModeFlow.value =
            preferences.getBoolean(
                KEY_GHOST_MODE,
                true
            )

        initialized = true

        NetDiagnostics.write(
            "GHOST_MODE INITIALIZED enabled=" +
                ghostModeFlow.value
        )
    }

    @Synchronized
    fun setGhostMode(
        context: Context,
        enabled: Boolean
    ): Boolean {

        initialize(context)

        val saved =
            context.applicationContext.getSharedPreferences(
                STORE,
                Context.MODE_PRIVATE
            ).edit()
                .putBoolean(
                    KEY_GHOST_MODE,
                    enabled
                )
                .commit()

        if (saved) {
            ghostModeFlow.value = enabled
        }

        return saved
    }

    fun isGhostModeEnabled(): Boolean =
        ghostModeFlow.value

    fun allowsReadReceipts(): Boolean =
        !ghostModeFlow.value

    @Synchronized
    fun <T> withReadReceiptPermission(
        action: () -> T
    ): T? {
        if (ghostModeFlow.value) return null

        return action()
    }
}