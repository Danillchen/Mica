package mica.android

internal fun attachmentSlots(existingCount: Int, replacing: Boolean): Int =
    if (replacing) OutgoingAttachmentLimits.MAX_ATTACHMENTS
    else (OutgoingAttachmentLimits.MAX_ATTACHMENTS - existingCount).coerceAtLeast(0)

internal fun requiresAttachmentReplacement(
    existing: List<OutgoingAttachmentType>,
    type: OutgoingAttachmentType
): Boolean = existing.any { it != type }

internal fun <T> toggleAttachmentSelection(
    selected: List<T>, item: T, available: Int
): List<T> = when {
    item in selected -> selected - item
    selected.size < available -> selected + item
    else -> selected
}
