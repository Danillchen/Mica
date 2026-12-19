package mica.android

/** UI-facing update state. All transitions are owned by the updater, not by Settings. */
internal sealed interface MimpUpdateState {
    data object Idle : MimpUpdateState
    data object Checking : MimpUpdateState
    data object UpToDate : MimpUpdateState
    data class Available(val version: String) : MimpUpdateState
    data class Downloading(val fraction: Float?) : MimpUpdateState
    data class Ready(val version: String) : MimpUpdateState
    data class PermissionRequired(val version: String) : MimpUpdateState
    data class Failure(val reason: FailureReason) : MimpUpdateState

    enum class FailureReason { Network, InvalidUpdate, Storage, InstallerUnavailable }
}
