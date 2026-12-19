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
