package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.store.Store

/**
 * [PlaybackStorageBackend] backed by M1's [Store] (`settings.json`,
 * `session.json`, `history.json`, `history_times.json`). All writes go
 * through the same atomic/locked JsonStore paths as M1 so desktop-compatible
 * JSON schemas and corrupt-file `.corrupt` recovery are preserved.
 *
 * Every method is called from [PlaybackStorage]'s serial IO executor; nothing
 * here touches the main thread.
 */
internal class AndroidPlaybackStorageBackend(
    private val store: Store,
) : PlaybackStorageBackend {
    override fun loadSettings(): Settings = store.loadSettings()

    override fun saveSettings(settings: Settings) {
        store.saveSettings(settings)
    }

    override fun loadSession(): SessionState = store.loadSession()

    override fun saveSession(session: SessionState) {
        store.saveSession(session)
    }

    override fun loadHistoryTop(): String? = store.loadHistory().firstOrNull()

    override fun recordHistory(trackId: String, atMs: Long) {
        store.recordHistory(trackId, atMs)
    }

    override fun loadLyricOffsets(): Map<String, Long> = store.loadLyricOffsets()

    override fun saveLyricOffsets(offsets: Map<String, Long>) {
        store.saveLyricOffsets(offsets)
    }
}
