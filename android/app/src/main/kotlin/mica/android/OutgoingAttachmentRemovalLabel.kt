package mica.android

private const val MAX_SPOKEN_ATTACHMENT_NAME = 64

internal fun outgoingAttachmentRemovalLabel(index: Int, count: Int, displayName: String): String {
    val action = "Удалить вложение"
    if (count < 2) return action

    val position = "$action ${index + 1} из $count"
    val name = displayName.trim()
    if (name.isEmpty()) return position
    val spoken = if (name.codePointCount(0, name.length) <= MAX_SPOKEN_ATTACHMENT_NAME) {
        name
    } else {
        name.substring(0, name.offsetByCodePoints(0, MAX_SPOKEN_ATTACHMENT_NAME)) + "…"
    }
    return "$position: $spoken"
}

internal data class ErrorDraftAttachmentScope(val chatId: String, val accountId: String?, val opening: Long)

internal class ErrorDraftAttachmentControls private constructor(
    val scope: ErrorDraftAttachmentScope,
    private val stagedIds: Set<String>,
    val removalEnabled: Boolean
) {
    fun removalId(clickedScope: ErrorDraftAttachmentScope, clickedId: String): String? =
        clickedId.takeIf { removalEnabled && clickedScope == scope && it in stagedIds }

    companion object {
        fun forHistoryError(scope: ErrorDraftAttachmentScope, historyFailed: Boolean, screenActive: Boolean,
                            locked: Boolean, stagedIds: List<String>): ErrorDraftAttachmentControls? =
            if (!historyFailed || !screenActive || stagedIds.isEmpty()) null
            else ErrorDraftAttachmentControls(scope, stagedIds.toSet(), removalEnabled = !locked)
    }
}
