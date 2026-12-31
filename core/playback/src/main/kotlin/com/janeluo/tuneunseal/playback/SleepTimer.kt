package com.janeluo.tuneunseal.playback

/**
 * Runtime-only sleep timer state (never persisted in `session.json`).
 *
 * Mirrors desktop `EngineCore` sleep timer semantics:
 * - a wall-clock countdown (`15/30/60` minutes in the UI) uses real time, so
 *   it keeps counting down while playback is paused and pauses playback when
 *   the deadline is reached (keeping the current position);
 * - `remainingMs` is refreshed on each tick, like desktop
 *   `EngineSnapshot::sleep_remaining_ms`, so tests and UI see a stable value
 *   between ticks;
 * - "after current track" stops playback when the current track reaches its
 *   natural end without advancing; arming it cancels any countdown;
 * - cancelling one mode does not implicitly cancel the other except where
 *   documented (`setCountdown` disarms after-current, `setAfterCurrent(true)`
 *   clears the countdown, `clear` cancels both);
 * - manual track change cancels after-current but keeps a countdown; clearing
 *   the queue cancels everything.
 */
class SleepTimer {
    var deadlineMs: Long? = null
        private set
    var remainingMs: Long? = null
        private set
    var afterCurrent: Boolean = false
        private set

    val isCountdownActive: Boolean get() = deadlineMs != null

    /** Start (or replace) a real-time countdown; a non-positive duration clears the countdown. */
    fun setCountdown(durationMs: Long, nowMs: Long) {
        if (durationMs <= 0L) {
            deadlineMs = null
            remainingMs = null
            return
        }
        deadlineMs = nowMs + durationMs
        remainingMs = durationMs
        afterCurrent = false
    }

    /** Arm or disarm "stop after current track". Arming clears any countdown. */
    fun setAfterCurrent(enabled: Boolean) {
        if (enabled) {
            deadlineMs = null
            remainingMs = null
        }
        afterCurrent = enabled
    }

    /** Cancel both countdown and after-current sleep options. */
    fun clear() {
        deadlineMs = null
        remainingMs = null
        afterCurrent = false
    }

    /**
     * Advance the countdown to [nowMs]. Returns true once when the deadline
     * was reached, after which the countdown is cleared. While paused the
     * remaining value still counts down because it uses wall-clock time.
     */
    fun onTick(nowMs: Long): Boolean {
        val deadline = deadlineMs ?: return false
        if (nowMs >= deadline) {
            deadlineMs = null
            remainingMs = null
            return true
        }
        remainingMs = deadline - nowMs
        return false
    }

    data class Snapshot(
        val remainingMs: Long? = null,
        val afterCurrent: Boolean = false,
    )

    fun snapshot(): Snapshot = Snapshot(remainingMs = remainingMs, afterCurrent = afterCurrent)
}
