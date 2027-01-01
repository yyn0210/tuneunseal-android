package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.library.TagEditResult
import com.janeluo.tuneunseal.library.TrackTagEdit

/**
 * Pure JVM-testable coordination of a successful tag save:
 * 1. persist the edit through the library gateway and obtain the normalized
 *    final tags ([TagEditResult.edit]);
 * 2. refresh the live playback snapshot (queue/current item metadata and the
 *    MediaSession notification via `PlaybackController.updateTrackMetadata`,
 *    which also marks the session dirty so the updated queue metadata is
 *    persisted);
 * 3. reload the library snapshot so every list shows the saved values;
 * 4. force-reload the lyrics of [trackId] when it is the current track so the
 *    immersive page reflects edited/added/cleared embedded lyrics immediately
 *    (Ready→Ready, Ready→NoLyrics, NoLyrics→Ready and Error→Ready).
 *
 * A failed edit throws before any playback/library state is touched.
 */
internal class TagSaveCoordinator(
    private val editTags: suspend (String, TrackTagEdit) -> TagEditResult,
    private val refreshLibrary: suspend () -> Unit,
    private val updatePlaybackMetadata: (id: String, title: String, artist: String, album: String) -> Unit,
    private val reloadLyrics: (trackId: String) -> Unit = {},
) {
    suspend fun save(trackId: String, edit: TrackTagEdit): TagEditResult {
        val result = editTags(trackId, edit)
        val saved = result.edit
        updatePlaybackMetadata(trackId, saved.title, saved.artist, saved.album)
        refreshLibrary()
        reloadLyrics(trackId)
        return result
    }
}
