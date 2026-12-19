package mica.android

/** In the reversed timeline, scrolling away can move within item zero without changing its index. */
internal fun shouldShowTimelineEndControl(
    canScrollToLatest: Boolean,
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    revealOffsetPx: Int
): Boolean = canScrollToLatest && (firstVisibleIndex > 0 || firstVisibleOffsetPx >= revealOffsetPx)
