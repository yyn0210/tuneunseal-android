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
        // A null retry delay also represents an in-flight retry write: the
        // engine exposes no delay while the write result is pending, so the
        // paused retry loop exits and waits for the callback.
        assertNull(pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = null, retryDelayMs = null))
        assertNull(pausedSessionRetryDelayMs(isPlaying = true, sleepRemainingMs = null, retryDelayMs = 1_000L))
        assertNull(pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = 500L, retryDelayMs = 1_000L))
        assertNull(pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = 0L, retryDelayMs = 1_000L))
    }

    @Test
    fun elapsed_retry_deadline_is_due_now_and_run_loop_never_ticks_without_suspending() {
        // Engine clamps an elapsed deadline to 0 so one suspended retry tick is
        // still scheduled; the retry loop coerces the delay to at least 1 ms
        // and ends if the engine still reports 0 after that tick.
        assertEquals(
            0L,
            pausedSessionRetryDelayMs(isPlaying = false, sleepRemainingMs = null, retryDelayMs = 0L),
        )
    }
}
