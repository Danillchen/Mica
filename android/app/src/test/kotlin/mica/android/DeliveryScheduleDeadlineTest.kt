package mica.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeliveryScheduleDeadlineTest {
    @Test fun exactDeadlineIsExpiredAndNoDateKeepsSendNow() {
        assertEquals(DeliveryScheduleStatus.SendNow, deliveryScheduleStatus(null, 10_000))
        assertEquals(DeliveryScheduleStatus.Ready, deliveryScheduleStatus(10_001, 10_000))
        assertEquals(DeliveryScheduleStatus.Expired, deliveryScheduleStatus(10_000, 10_000))
        assertEquals(DeliveryScheduleStatus.Expired, deliveryScheduleStatus(9_999, 10_000))
    }

    @Test fun refreshWakesAtTheDeadlineAndRemainsBoundedForWallClockChanges() {
        assertNull(deliveryScheduleRefreshDelayMillis(null, now = 100))
        assertEquals(60_000L, deliveryScheduleRefreshDelayMillis(120_000L, now = 0))
        assertEquals(1L, deliveryScheduleRefreshDelayMillis(120_000L, now = 119_999))
        assertEquals(60_000L, deliveryScheduleRefreshDelayMillis(120_000L, now = 120_000))
        assertEquals(2_000L, deliveryScheduleRefreshDelayMillis(120_000L, now = 118_000))
        assertEquals(60_000L, deliveryScheduleRefreshDelayMillis(Long.MAX_VALUE, now = Long.MIN_VALUE))
    }

    @Test fun aPreviouslyEnabledButNowExpiredTapDoesNotInvokeCloseOrSend() {
        val selected = 2_000L
        var closeCount = 0
        val submitted = mutableListOf<Pair<Boolean, Long?>>()
        val onAccept = { notify: Boolean, time: Long? ->
            closeCount++
            submitted.add(notify to time)
            Unit
        }

        assertEquals(DeliveryScheduleStatus.Ready, deliveryScheduleStatus(selected, 1_999))
        assertFalse(submitDeliveryIfCurrent(selected, silent = true, now = 2_000, submit = onAccept))
        assertFalse(submitDeliveryIfCurrent(selected, silent = true, now = 2_001, submit = onAccept))
        assertEquals(0, closeCount)
        assertTrue(submitted.isEmpty())

        assertTrue(submitDeliveryIfCurrent(3_000, silent = true, now = 2_002, submit = onAccept))
        assertEquals(1, closeCount)
        assertEquals(listOf(false to 3_000L), submitted)
    }

    @Test fun onlyAnExplicitCallSubmitsAndImmediateSendKeepsItsSoundOption() {
        val submitted = mutableListOf<Pair<Boolean, Long?>>()
        deliveryScheduleRefreshDelayMillis(10_000, now = 10_000)
        deliveryScheduleStatus(10_000, now = 10_000)
        assertTrue(submitted.isEmpty())
        assertTrue(submitDeliveryIfCurrent(null, silent = false, now = 10_000) { notify, time ->
            submitted += notify to time
        })
        assertEquals(listOf(true to null), submitted)
    }
}
