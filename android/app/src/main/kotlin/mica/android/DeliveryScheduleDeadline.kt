package mica.android

internal enum class DeliveryScheduleStatus { SendNow, Ready, Expired }

internal fun deliveryScheduleStatus(scheduledAt: Long?, now: Long): DeliveryScheduleStatus = when {
    scheduledAt == null -> DeliveryScheduleStatus.SendNow
    scheduledAt > now -> DeliveryScheduleStatus.Ready
    else -> DeliveryScheduleStatus.Expired
}

private const val MAX_DELIVERY_CLOCK_REFRESH_MS = 60_000L

internal fun deliveryScheduleRefreshDelayMillis(scheduledAt: Long?, now: Long): Long? {
    if (scheduledAt == null) return null
    // A selected time can become future again if the user corrects the device's wall clock.
    if (scheduledAt <= now) return MAX_DELIVERY_CLOCK_REFRESH_MS
    val remaining = scheduledAt - now
    return if (remaining > 0) minOf(remaining, MAX_DELIVERY_CLOCK_REFRESH_MS) else MAX_DELIVERY_CLOCK_REFRESH_MS
}

/** Use a fresh clock reading from the explicit tap, not an earlier enabled rendering. */
internal fun submitDeliveryIfCurrent(
    scheduledAt: Long?,
    silent: Boolean,
    now: Long,
    submit: (notify: Boolean, scheduledAt: Long?) -> Unit
): Boolean {
    if (deliveryScheduleStatus(scheduledAt, now) == DeliveryScheduleStatus.Expired) return false
    submit(!silent, scheduledAt)
    return true
}
