package com.janeluo.tuneunseal.model

/**
 * Persisted playback session (`session.json`).
 *
 * Mirrors desktop `SessionState`: `queue`, `current_index` (nullable),
 * `position_ms`. M2 owns the 2-second throttled saving and resume behaviour;
 * M1-A only provides the schema and sanitizers.
 */
data class SessionState(
    val queue: List<QueueItem> = emptyList(),
    val currentIndex: Int? = null,
    val positionMs: Long = 0L,
)

/**
 * Filter a session to queue entries whose source still exists and keep the
 * current index / saved position consistent with the filtered queue.
 *
 * Behaviour matches desktop `sanitize_session`:
 * - entries for which [exists] returns false are removed;
 * - if the current item survives, its adjusted index is kept and position is
 *   clamped to its duration (only when duration > 0);
 * - otherwise the index is clamped into the remaining queue (or 0 when there
 *   was no current index) and position resets to 0;
 * - an empty surviving queue returns the default (empty) session.
 */
fun sanitizeSession(
    session: SessionState,
    exists: (String) -> Boolean,
): SessionState {
    val originalIndex = session.currentIndex
    val surviving = ArrayList<QueueItem>()
    var survivingCurrent: Int? = null
    session.queue.forEachIndexed { index, item ->
        if (exists(item.path)) {
            if (originalIndex == index) survivingCurrent = surviving.size
            surviving.add(item)
        }
    }
    if (surviving.isEmpty()) return SessionState()
    val current = survivingCurrent
    return if (current != null) {
        val duration = surviving[current].durationMs
        val position = if (duration > 0) minOf(session.positionMs, duration) else session.positionMs
        SessionState(queue = surviving, currentIndex = current, positionMs = position)
    } else {
        val index = when {
            originalIndex != null -> minOf(originalIndex, surviving.size - 1)
            else -> 0
        }
        SessionState(queue = surviving, currentIndex = index, positionMs = 0L)
    }
}
