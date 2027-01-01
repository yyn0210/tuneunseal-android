package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.designsystem.model.LyricsSourceUi
import com.janeluo.tuneunseal.feature.lyrics.LyricsUiState
import com.janeluo.tuneunseal.library.LyricsSource
import com.janeluo.tuneunseal.library.TrackInspection
import com.janeluo.tuneunseal.model.Lyrics
import kotlinx.coroutines.CancellationException

/**
 * Pure JVM-testable mapping of a successful track inspection to the lyrics UI
 * state. `inspection == null` means "no such track / no lyrics" (NoLyrics),
 * while a thrown non-cancellation exception from the loader means a real read
 * failure and maps to [LyricsUiState.Error] (retryable).
 */
internal fun resolveLyricsUiState(
    trackId: String,
    inspection: TrackInspection?,
    parse: (String) -> Lyrics,
    mapSource: (LyricsSource) -> LyricsSourceUi,
): LyricsUiState {
    val source = inspection?.lyricsSource?.let(mapSource) ?: LyricsSourceUi.NONE
    val parsed = inspection?.lyrics?.takeIf { it.isNotBlank() }?.let(parse)
    return if (parsed != null && !parsed.isEmpty()) {
        LyricsUiState.Ready(trackId, parsed, source)
    } else {
        LyricsUiState.NoLyrics(trackId, source)
    }
}

/**
 * Runs the inspect call and maps both a missing track (NoLyrics) and a real
 * read failure (Error + retry) explicitly, so read failures never masquerade
 * as "no lyrics".
 */
internal suspend fun loadLyricsUiState(
    trackId: String,
    inspect: suspend () -> TrackInspection?,
    parse: (String) -> Lyrics,
    mapSource: (LyricsSource) -> LyricsSourceUi,
): LyricsUiState = try {
    resolveLyricsUiState(trackId, inspect(), parse, mapSource)
} catch (t: Throwable) {
    if (t is CancellationException) throw t
    LyricsUiState.Error(trackId)
}
