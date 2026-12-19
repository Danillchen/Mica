package mica.android

import java.util.concurrent.Semaphore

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

/** Only the currently open conversation can own a local preparation. Retiring it is synchronous. */
internal class AttachmentPreparationSlot {
    class Attempt internal constructor(val chatId: String, val generation: Long)

    private var current: Attempt? = null

    operator fun contains(chatId: String): Boolean = current?.chatId == chatId

    fun begin(chatId: String, generation: Long): Attempt? {
        if (current != null) return null
        return Attempt(chatId, generation).also { current = it }
    }

    fun canPublish(attempt: Attempt, chatId: String?, generation: Long): Boolean =
        current === attempt && attempt.chatId == chatId && attempt.generation == generation

    fun finish(attempt: Attempt): Boolean {
        if (current !== attempt) return false
        current = null
        return true
    }

    fun retire(): Boolean {
        val attempt = current ?: return false
        return finish(attempt)
    }
}

/** Count physical provider work, not the lifetime of the screen waiting for it. Never queue another worker. */
internal class AttachmentPreparationWorkers(maxWorkers: Int) {
    private val slots = Semaphore(maxWorkers.also { require(it > 0) })

    fun <T : Any> runIfAvailable(work: () -> T): T? {
        if (!slots.tryAcquire()) return null
        return try {
            work()
        } finally {
            slots.release()
        }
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
