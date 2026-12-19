package mica.android

internal data class AttachmentPreparationBatch<T>(
    val attachments: List<T>,
    val rejected: Int,
    val alreadyAttached: Int
) {
    fun feedback(): String? {
        if (rejected == 0 && alreadyAttached == 0) return null
        if (attachments.isEmpty() && rejected == 0) return "Выбранные вложения уже прикреплены."
        if (attachments.isEmpty() && alreadyAttached == 0) return "Не добавлено ни одного вложения: $rejected."

        return buildList {
            if (attachments.isNotEmpty()) add("Добавлено: ${attachments.size}.")
            if (rejected > 0) add("Не добавлено: $rejected.")
            if (alreadyAttached > 0) add("Уже прикреплено: $alreadyAttached.")
        }.joinToString(" ")
    }
}

/** Counts each selected file once without treating an existing attachment as an unreadable file. */
internal fun <Key, T> prepareAttachmentBatch(
    selected: List<Key>,
    existing: List<T>,
    maxCount: Int,
    maxBytes: Long,
    keyOf: (T) -> Key,
    sizeOf: (T) -> Long?,
    inspect: (Key) -> T?
): AttachmentPreparationBatch<T> {
    val accepted = mutableListOf<T>()
    val attachedKeys = existing.mapTo(mutableSetOf(), keyOf)
    var remainingBytes = maxBytes - existing.sumOf { sizeOf(it) ?: 0L }
    var rejected = 0
    var alreadyAttached = 0

    for (key in selected.distinct()) {
        if (key in attachedKeys) {
            alreadyAttached++
            continue
        }
        if (existing.size + accepted.size >= maxCount) {
            rejected++
            continue
        }
        val attachment = inspect(key)
        val size = attachment?.let(sizeOf) ?: 0L
        if (attachment == null || size > remainingBytes) {
            rejected++
            continue
        }
        remainingBytes -= size
        accepted.add(attachment)
    }
    return AttachmentPreparationBatch(accepted, rejected, alreadyAttached)
}
