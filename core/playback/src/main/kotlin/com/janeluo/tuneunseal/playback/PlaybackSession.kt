package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.sanitizeSession

/**
 * Startup session restore helper shared by the service and JVM tests.
 *
 * - Removes queue entries whose source no longer exists ([exists], backed by
 *   SAF/File existence checks on Android);
 * - keeps the surviving current item and clamps its saved position, else
 *   clamps the index and resets the position to 0 (`sanitizeSession`);
 * - restores the queue in a paused state at the saved position without
 *   starting playback.
 */
object PlaybackSession {
    fun sanitize(saved: SessionState, exists: (String) -> Boolean): SessionState =
        sanitizeSession(saved, exists)

    fun restore(engine: PlaybackEngine, saved: SessionState, exists: (String) -> Boolean): SessionState {
        val sanitized = sanitizeSession(saved, exists)
        engine.restore(sanitized)
        return sanitized
    }
}

/**
 * Default in-memory [SessionStore] used by JVM tests and as a safe fallback
 * when no Android store is attached.
 */
class InMemorySessionStore(
    initial: SessionState = SessionState(),
    private val history: MutableList<String> = ArrayList(),
) : SessionStore {
    var saved: SessionState = initial
        private set
    var saveCount: Int = 0
        private set
    val historyWrites: MutableList<Pair<String, Long>> = ArrayList()

    override fun loadSession(): SessionState = saved

    override fun saveSession(session: SessionState) {
        saved = session
        saveCount += 1
    }

    override fun historyTop(): String? = history.firstOrNull()

    override fun recordHistory(trackId: String, atMs: Long) {
        history.remove(trackId)
        history.add(0, trackId)
        if (history.size > 100) history.removeAt(history.size - 1)
        historyWrites.add(trackId to atMs)
    }
}
