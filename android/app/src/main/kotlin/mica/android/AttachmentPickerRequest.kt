package mica.android

internal enum class OutgoingAttachmentType { Photo, Video, Voice, File }

/** Routing metadata only. Never save a selected URI in the Activity's state. */
internal data class AttachmentPickerRequest(
    val chatId: String,
    val type: OutgoingAttachmentType
) {
    fun save(): ArrayList<String> = arrayListOf(chatId, type.name)

    fun resultChat(activeChatId: String?): String? = chatId.takeIf { it == activeChatId }

    companion object {
        fun restore(saved: List<String>?): AttachmentPickerRequest? {
            if (saved?.size != 2 || saved[0].isBlank()) return null
            val type = OutgoingAttachmentType.entries.firstOrNull {
                it != OutgoingAttachmentType.Voice && it.name == saved[1]
            } ?: return null
            return AttachmentPickerRequest(saved[0], type)
        }
    }
}
