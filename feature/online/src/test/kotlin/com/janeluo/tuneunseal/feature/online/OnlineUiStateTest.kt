package com.janeluo.tuneunseal.feature.online

import com.janeluo.tuneunseal.online.HiddenReason
import com.janeluo.tuneunseal.online.OnlinePluginAvailability
import com.janeluo.tuneunseal.online.OnlineSourceError
import com.janeluo.tuneunseal.online.OnlineTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineUiStateTest {

    private fun track(
        id: String,
        source: String = "com.example.src",
        title: String = "歌曲 $id",
        artist: String = "歌手 $id",
        album: String = "专辑 $id",
        durationMs: Long = 180_000,
        format: String = "mp3",
        sizeBytes: Long = 4_000_000,
        playable: Boolean = true,
        hiddenReason: HiddenReason? = null,
    ): OnlineTrack = OnlineTrack(
        sourceId = source,
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        format = format,
        sizeBytes = sizeBytes,
        playable = playable,
        hiddenReason = hiddenReason,
    )

    @Test
    fun `missing metadata renders placeholders`() {
        val missing = track("1", title = "", artist = " ", album = "", durationMs = 0, format = "", sizeBytes = 0)
        assertEquals(MISSING_PLACEHOLDER, onlineTitleText(missing))
        assertEquals(UNKNOWN_ARTIST, onlineArtistText(missing))
        assertEquals(UNKNOWN_ALBUM, onlineAlbumText(missing))
        assertEquals(MISSING_PLACEHOLDER, onlineDurationText(missing))
        assertEquals(MISSING_PLACEHOLDER, onlineFormatText(missing))
        assertEquals(MISSING_PLACEHOLDER, onlineSizeText(missing))
    }

    @Test
    fun `values format for duration format and size columns`() {
        val t = track("1", durationMs = 245_000, format = "FLAC", sizeBytes = 10 * 1024 * 1024)
        assertEquals("4:05", onlineDurationText(t))
        assertEquals("FLAC", onlineFormatText(t))
        assertTrue(onlineSizeText(t).contains("MB"))
    }

    @Test
    fun `visible tracks hide unplayable by default and show them when toggled`() {
        val playable = track("ok")
        val trial = track("trial", playable = false, hiddenReason = HiddenReason.TRIAL_CLIP)
        val noLink = track("nolink", playable = false, hiddenReason = HiddenReason.NO_LINK)
        val tracks = listOf(playable, trial, noLink)
        assertEquals(listOf(playable), com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, false, ""))
        assertEquals(tracks, com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, true, ""))
        val state = OnlineUiState(tracks = tracks)
        assertEquals(listOf(playable), state.visibleTracks)
        assertEquals(2, state.hiddenCount)
        assertEquals("已隐藏 2 首（未找到直链 1 / 仅试听 1）", state.hiddenSummary)
        val shown = state.copy(showHidden = true)
        assertEquals(3, shown.visibleTracks.size)
    }

    @Test
    fun `filter supports multi keyword AND field prefixes and chinese colons`() {
        val a = track("1", title = "Moonlight Sonata", artist = "Beethoven", album = "Classics")
        val b = track("2", title = "Moonlight Drive", artist = "The Doors", album = "Strange Days")
        val tracks = listOf(a, b)

        assertEquals(
            tracks,
            com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, false, "moonlight"),
        )
        assertEquals(
            listOf(a),
            com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, false, "moonlight beethoven"),
        )
        assertEquals(
            listOf(b),
            com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, false, "歌手：doors"),
        )
        assertEquals(
            listOf(a),
            com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, false, "artist:beethoven album:classics"),
        )
        assertEquals(
            listOf(b),
            com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, false, "歌名:drive"),
        )
        assertTrue(
            com.janeluo.tuneunseal.online.visibleOnlineTracks(tracks, false, "不存在").isEmpty(),
        )
        val state = OnlineUiState(tracks = tracks, filterText = "drive")
        assertEquals(listOf(b), state.visibleTracks)
    }

    @Test
    fun `selection helpers toggle visible playable rows and prune stale keys`() {
        val a = track("a")
        val b = track("b")
        val hidden = track("h", playable = false, hiddenReason = HiddenReason.NO_LINK)
        val visible = listOf(a, hidden, b)
        val selected = toggleSelectAllVisible(emptySet(), visible, true)
        assertEquals(setOf("com.example.src:a", "com.example.src:b"), selected)
        assertEquals(emptySet<String>(), toggleSelectAllVisible(selected, visible, false))
        assertEquals(selected, toggleSelectAllVisible(selected, listOf(a), true))
        assertEquals(setOf("com.example.src:a"), pruneSelection(setOf("com.example.src:a", "stale:x"), visible))
        val state = OnlineUiState(tracks = visible, selectedKeys = selected)
        assertTrue(state.allVisibleSelected)
        assertEquals(2, state.selectedPlayableCount)
    }

    @Test
    fun `limit sanitizer clamps to supported range`() {
        assertEquals(5, sanitizeLimitInput(Int.MIN_VALUE))
        assertEquals(5, sanitizeLimitInput(0))
        assertEquals(20, sanitizeLimitInput(20))
        assertEquals(50, sanitizeLimitInput(999))
        assertEquals(50, sanitizeLimitInput(Int.MAX_VALUE))
    }

    @Test
    fun `source names fall back to id and errors include source name`() {
        val sources = listOf(OnlineSourceUi("s1", "示例音源", true), OnlineSourceUi("s2", " ", false))
        assertEquals("示例音源", onlineSourceName(sources, "s1"))
        assertEquals("s2", onlineSourceName(sources, "s2"))
        assertEquals("missing", onlineSourceName(sources, "missing"))
        assertEquals("示例音源：超时", formatSourceError(sources, OnlineSourceError("s1", "超时")))
        assertEquals("s2：HTTP 500", formatSourceError(sources, OnlineSourceError("s2", "HTTP 500")))
    }

    @Test
    fun `search guard and unplayable labels`() {
        assertTrue(canStartSearch(false))
        assertFalse(canStartSearch(true))
        assertEquals("仅试听片段", onlineUnplayableLabel(HiddenReason.TRIAL_CLIP))
        assertEquals("未找到直链", onlineUnplayableLabel(HiddenReason.NO_LINK))
        assertEquals("未找到直链", onlineUnplayableLabel(null))
    }

    @Test
    fun `default state carries expected availability limit and empty derived values`() {
        val state = OnlineUiState()
        assertEquals(OnlinePluginAvailability.NOT_INSTALLED, state.availability)
        assertEquals(20, state.limit)
        assertFalse(state.hasSearched)
        assertFalse(state.searching)
        assertTrue(state.visibleTracks.isEmpty())
        assertNull(state.hiddenSummary)
        assertFalse(state.allVisibleSelected)
        assertEquals(0, state.selectedPlayableCount)
    }
}
