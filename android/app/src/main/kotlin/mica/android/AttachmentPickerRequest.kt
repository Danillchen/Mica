package mica.android

internal enum class OutgoingAttachmentType { Photo, Video, Voice, File }

/** Local conversation identity. A transport reconnect is deliberately not a new local opening. */
internal data class AttachmentPickerScope(val ownerLifetime: String, val accountId: String?, val chatId: String, val opening: Long)

internal enum class AttachmentPickerHistory { Ready, Failed, Unavailable }

/** Routing metadata only. Never save a selected URI in the Activity's state. */
internal data class AttachmentPickerRequest(
    val scope: AttachmentPickerScope,
    val type: OutgoingAttachmentType
) {
    fun save(): ArrayList<String> = arrayListOf(scope.ownerLifetime, scope.accountId.orEmpty(), scope.chatId,
        scope.opening.toString(), type.name)

    fun matches(activeScope: AttachmentPickerScope?, returnedType: OutgoingAttachmentType): Boolean =
        type != OutgoingAttachmentType.Voice && type == returnedType && activeScope == scope

    fun canStageLocally(activeScope: AttachmentPickerScope?, returnedType: OutgoingAttachmentType,
                        history: AttachmentPickerHistory): Boolean =
        matches(activeScope, returnedType) && history != AttachmentPickerHistory.Unavailable

    companion object {
        fun restore(saved: List<String>?): AttachmentPickerRequest? {
            if (saved?.size != 5 || saved[0].isBlank() || saved[2].isBlank()) return null
            val accountId = saved[1].takeIf(String::isNotEmpty)
            if (accountId?.isBlank() == true) return null
            val opening = saved[3].toLongOrNull()?.takeIf { it > 0L && it.toString() == saved[3] } ?: return null
            val type = OutgoingAttachmentType.entries.firstOrNull {
                it != OutgoingAttachmentType.Voice && it.name == saved[4]
            } ?: return null
            return AttachmentPickerRequest(AttachmentPickerScope(saved[0], accountId, saved[2], opening), type)
        }
    }
}
