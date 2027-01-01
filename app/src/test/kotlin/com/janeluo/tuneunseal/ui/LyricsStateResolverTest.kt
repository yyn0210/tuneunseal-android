package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.designsystem.model.LyricsSourceUi
import com.janeluo.tuneunseal.feature.lyrics.LyricsUiState
import com.janeluo.tuneunseal.library.LyricsSource
import com.janeluo.tuneunseal.library.TrackInspection
import com.janeluo.tuneunseal.model.Lyrics
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsStateResolverTest {

    private fun inspection(lyrics: String?, source: LyricsSource = LyricsSource.EMBEDDED) = TrackInspection(
        trackId = "t1",
        fileName = "sample.mp3",
        format = "mp3",
        durationMs = 60_000,
        sizeBytes = 1024,
        hasSidecarLrc = source == LyricsSource.SIDECAR_LRC,
        editability = com.janeluo.tuneunseal.library.TrackEditability.EDITABLE,
        inTree = true,
        localSourceLabel = "Music",
        lyricsSource = source,
        lyrics = lyrics,
    )

    private val mapSource: (LyricsSource) -> LyricsSourceUi = {
        when (it) {
            LyricsSource.SIDECAR_LRC -> LyricsSourceUi.SIDECAR_LRC
            LyricsSource.EMBEDDED -> LyricsSourceUi.EMBEDDED
            LyricsSource.NONE -> LyricsSourceUi.NONE
        }
    }

    @Test
    fun inspectionWithTimedLyrics_mapsToReadyWithSource() = runBlocking {
        val state = loadLyricsUiState(
            trackId = "t1",
            inspect = { inspection("[00:01.00]hello", LyricsSource.SIDECAR_LRC) },
            parse = Lyrics::parse,
            mapSource = mapSource,
        )
        assertTrue(state is LyricsUiState.Ready)
        state as LyricsUiState.Ready
        assertEquals("t1", state.trackId)
        assertEquals(LyricsSourceUi.SIDECAR_LRC, state.source)
        assertEquals(1, state.lyrics.lines.size)
    }

    @Test
    fun missingTrackOrBlankLyrics_mapsToNoLyrics() = runBlocking {
        val missing = loadLyricsUiState(
            trackId = "t1",
            inspect = { null },
            parse = Lyrics::parse,
            mapSource = mapSource,
        )
        assertEquals(LyricsUiState.NoLyrics("t1", LyricsSourceUi.NONE), missing)

        val blank = loadLyricsUiState(
            trackId = "t1",
            inspect = { inspection("   ") },
            parse = Lyrics::parse,
            mapSource = mapSource,
        )
        assertEquals(LyricsUiState.NoLyrics("t1", LyricsSourceUi.EMBEDDED), blank)

        val untimed = loadLyricsUiState(
            trackId = "t1",
            inspect = { inspection("[ti:only metadata]\nplain text") },
            parse = Lyrics::parse,
            mapSource = mapSource,
        )
        assertEquals(LyricsUiState.NoLyrics("t1", LyricsSourceUi.EMBEDDED), untimed)
    }

    @Test
    fun readFailure_mapsToRetryableErrorInsteadOfNoLyrics() = runBlocking {
        val state = loadLyricsUiState(
            trackId = "t1",
            inspect = { throw IllegalStateException("library.json unreadable") },
            parse = Lyrics::parse,
            mapSource = mapSource,
        )
        assertEquals(LyricsUiState.Error("t1"), state)
    }
}
