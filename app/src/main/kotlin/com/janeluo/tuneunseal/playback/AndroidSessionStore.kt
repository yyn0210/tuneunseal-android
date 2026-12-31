package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.store.Store

/**
 * Bridges the pure [PlaybackEngine] persistence hooks to M1's [Store]
 * (`session.json`, `history.json`, `history_times.json`). All writes go
 * through the same atomic/locked JsonStore paths as M1 so desktop-compatible
 * JSON schemas and corrupt-file `.corrupt` recovery are preserved.
 */
internal class AndroidSessionStore(
    private val store: Store,
    private val onHistoryChanged: () -> Unit = {},
) : SessionStore {
    override fun loadSession(): SessionState = store.loadSession()

    override fun saveSession(session: SessionState) {
        store.saveSession(session)
    }

    override fun historyTop(): String? = store.loadHistory().firstOrNull()

    override fun recordHistory(trackId: String, atMs: Long) {
        store.recordHistory(trackId, atMs)
        onHistoryChanged()
    }
}
