package com.janeluo.tuneunseal.playback

import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/**
 * Paused session-write retry loop used by
 * [PlaybackController.schedulePausedSessionRetry].
 *
 * The tick loop only runs while playing or counting down a sleep timer, so a
 * failed session write while paused is retried here. Two invariants keep this
 * loop from ever spinning on the main thread:
 *
 * 1. Every iteration suspends before ticking ([delayFn], at least 1 ms), so the
 *    main looper can always deliver asynchronous `postToMain` write results
 *    and observe cancellation.
 * 2. After a tick it re-arms only when the engine reports a positive remaining
 *    delay. [PlaybackEngine.sessionRetryDelayMs] returns null while a write is
 *    in flight or no retry is pending, so the retry tick ends the loop and the
 *    write-result callback re-arms it on failure (or clears it on success). A
 *    zero/non-positive remainder also ends the loop instead of ticking again
 *    synchronously.
 */
internal suspend fun runPausedSessionRetryLoop(
    initialDelayMs: Long,
    engine: PlaybackEngine,
    onAfterTick: () -> Unit = {},
    delayFn: suspend (Long) -> Unit = { delay(it) },
    isActive: (() -> Boolean)? = null,
) {
    val ctx = coroutineContext
    val active: () -> Boolean = isActive ?: { ctx.isActive }
    var nextDelay = initialDelayMs
    while (active()) {
        delayFn(nextDelay.coerceAtLeast(1L))
        if (!active()) break
        engine.tick()
        onAfterTick()
        val after = engine.snapshot()
        val rearm = pausedSessionRetryDelayMs(
            isPlaying = after.isPlaying,
            sleepRemainingMs = after.sleepRemainingMs,
            retryDelayMs = engine.sessionRetryDelayMs(),
        ) ?: break
        if (rearm <= 0L) break
        nextDelay = rearm
    }
}
