package com.janeluo.tuneunseal.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PausedSessionRetryTest {

    @Test
    fun pending_retry_while_paused_yields_delay_and_rearms_after_early_tick() {
        // Failed paused write -> 1000 ms backoff.
        assertEquals(
            1_000L,
            pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = null, retryDelayMs = 1_000L),
        )
        // A tick fired 100 ms later did not clear the pending retry: the
        // remaining 900 ms is returned so the job re-arms instead of stopping.
        assertEquals(
            900L,
            pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = null, retryDelayMs = 900L),
        )
    }

    @Test
    fun no_retry_or_non_paused_state_returns_null() {
        assertNull(pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = null, retryDelayMs = null))
        assertNull(pausedSessionRetryDelayMs(isPlaying = true, sleepRemainingMs = null, retryDelayMs = 1_000L))
        assertNull(pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = 500L, retryDelayMs = 1_000L))
    }
}
