package mica.android

internal enum class TimelineFollowAction { Stay, FollowArrival, MoveToLatest }

/** Reversed lazy lists may reindex the old newest item before processing the arrival. */
internal fun timelineFollowAction(
    previousNewestId: String?,
    newestId: String?,
    explicitRequest: Boolean,
    firstVisibleId: String?,
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    scrolling: Boolean,
    nearEndOffsetPx: Int
): TimelineFollowAction {
    if (newestId == null) return TimelineFollowAction.Stay
    if (explicitRequest) return TimelineFollowAction.MoveToLatest
    if (previousNewestId == null || newestId == previousNewestId || scrolling ||
        firstVisibleOffsetPx >= nearEndOffsetPx) return TimelineFollowAction.Stay

    val stillAnchoredToOldEnd = firstVisibleId == previousNewestId
    val newEndAlreadyVisible = firstVisibleIndex == 0 && firstVisibleId == newestId
    return if (stillAnchoredToOldEnd || newEndAlreadyVisible) TimelineFollowAction.FollowArrival
    else TimelineFollowAction.Stay
}
