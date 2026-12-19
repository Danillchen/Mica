package mica.android

/** Keep automatic attempts once per boundary without removing the manual fallback for a declined request. */
internal fun nextOlderHistoryBoundary(
    canLoad: Boolean,
    oldestId: String?,
    requestedId: String?,
    awaitingAcknowledgment: Boolean,
    explicit: Boolean = false
): String? = oldestId?.takeIf { canLoad && !awaitingAcknowledgment && (explicit || it != requestedId) }

internal fun shouldShowOlderHistoryAction(
    requestBoundary: String?,
    oldestMeasuredKey: Any?,
    canScrollOlder: Boolean,
    scrolling: Boolean
): Boolean = requestBoundary != null && requestBoundary == oldestMeasuredKey && !canScrollOlder && !scrolling
