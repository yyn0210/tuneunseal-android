package com.janeluo.tuneunseal.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {

    @Test
    fun countdown_uses_real_time_and_expires_once() {
        val timer = SleepTimer()
        timer.setCountdown(60_000L, nowMs = 1_000L)
        assertEquals(60_000L, timer.remainingMs)
        assertFalse(timer.onTick(30_999L))
        assertEquals(30_001L, timer.remainingMs)
        assertFalse(timer.onTick(60_999L))
        assertEquals(1L, timer.remainingMs)
        assertTrue(timer.onTick(61_000L))
        assertFalse(timer.isCountdownActive)
        assertNull(timer.remainingMs)
        assertFalse(timer.onTick(70_000L))
    }

    @Test
    fun non_positive_countdown_clears_only_countdown() {
        val timer = SleepTimer()
        timer.setAfterCurrent(true)
        timer.setCountdown(10_000L, 0L)
        assertFalse(timer.afterCurrent)
        timer.setAfterCurrent(true)
        timer.setCountdown(0L, 0L)
        assertNull(timer.deadlineMs)
        assertTrue(timer.afterCurrent)
    }

    @Test
    fun after_current_disarms_countdown_and_vice_versa() {
        val timer = SleepTimer()
        timer.setCountdown(60_000L, 0L)
        timer.setAfterCurrent(true)
        assertNull(timer.deadlineMs)
        assertTrue(timer.afterCurrent)
        timer.setCountdown(60_000L, 0L)
        assertFalse(timer.afterCurrent)
        assertTrue(timer.isCountdownActive)
    }

    @Test
    fun clear_cancels_both() {
        val timer = SleepTimer()
        timer.setCountdown(60_000L, 0L)
        timer.clear()
        assertNull(timer.deadlineMs)
        assertFalse(timer.afterCurrent)
        assertFalse(timer.onTick(100_000L))
    }
}
