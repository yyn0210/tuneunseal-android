package com.janeluo.tuneunseal.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTest {

    // -----------------------------------------------------------------------
    // Playback speed (desktop `playback_speed_presets_and_labels`)
    // -----------------------------------------------------------------------

    @Test
    fun playback_speed_presets_and_labels() {
        for (preset in PLAYBACK_SPEEDS) {
            assertEquals(preset, sanitizePlaybackSpeed(preset), 0.0)
        }
        assertEquals(1.0, sanitizePlaybackSpeed(3.0), 0.0)
        assertEquals(1.0, sanitizePlaybackSpeed(Double.NaN), 0.0)
        assertEquals(1.0, sanitizePlaybackSpeed(Double.POSITIVE_INFINITY), 0.0)
        assertEquals("1.0x", playbackSpeedLabel(1.0))
        assertEquals("0.75x", playbackSpeedLabel(0.75))
        assertEquals("1.5x", playbackSpeedLabel(1.5))
        assertEquals("2.0x", playbackSpeedLabel(2.0))
        // Within the desktop 1e-3 tolerance the nearest preset wins.
        assertEquals(1.5, sanitizePlaybackSpeed(1.5004), 0.0)
        assertEquals(1.0, sanitizePlaybackSpeed(1.502), 0.0)
    }

    @Test
    fun settings_defaults_match_desktop() {
        val s = Settings()
        assertEquals(ThemeMode.DARK, s.theme)
        assertEquals(0.8, s.volume, 0.0)
        assertFalse(s.muted)
        assertEquals(PlayMode.REPEAT_ALL, s.playMode)
        assertTrue(s.eqEnabled)
        assertEquals("flat", s.eqPreset)
        assertEquals(List(10) { 0.0 }, s.eqGainsDb)
        assertFalse(s.loudnessEnabled)
        assertFalse(s.autoCheckUpdates)
        assertEquals("", s.updateUrl)
        assertEquals("", DEFAULT_UPDATE_URL)
        assertTrue(s.closeToTray)
        assertEquals(1.0, s.playbackSpeed, 0.0)
        assertTrue(s.onlineSources.isEmpty())
        assertFalse(s.onlineSourcesSet)
        assertEquals(20, s.onlineLimit)
        assertEquals("", s.downloadDir)
        assertTrue(s.disabledPlugins.isEmpty())
        assertFalse(s.legalNoticeAccepted)
        assertEquals(1.0, DEFAULT_PLAYBACK_SPEED, 0.0)
        assertEquals(10, EQ_FREQUENCIES_HZ.size)
        assertEquals(31.0, EQ_FREQUENCIES_HZ.first(), 0.0)
        assertEquals(16000.0, EQ_FREQUENCIES_HZ.last(), 0.0)
        assertEquals(EQ_BAND_COUNT, s.eqGainsDb.size)
    }

    @Test
    fun enums_keep_desktop_labels_next_and_json_values() {
        assertEquals("顺序播放", PlayMode.SEQUENTIAL.label)
        assertEquals("列表循环", PlayMode.REPEAT_ALL.label)
        assertEquals("单曲循环", PlayMode.REPEAT_ONE.label)
        assertEquals("随机播放", PlayMode.SHUFFLE.label)
        assertEquals(PlayMode.REPEAT_ALL, PlayMode.SEQUENTIAL.next())
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.REPEAT_ALL.next())
        assertEquals(PlayMode.SHUFFLE, PlayMode.REPEAT_ONE.next())
        assertEquals(PlayMode.SEQUENTIAL, PlayMode.SHUFFLE.next())
        assertEquals(PlayMode.REPEAT_ALL, PlayMode.fromJson("repeat_all"))
        assertNull(PlayMode.fromJson("RepeatAll"))
        assertEquals("深色", ThemeMode.DARK.label)
        assertEquals("浅色", ThemeMode.LIGHT.label)
        assertEquals(ThemeMode.LIGHT, ThemeMode.DARK.toggled())
        assertEquals(ThemeMode.DARK, ThemeMode.LIGHT.toggled())
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromJson("light"))
        assertNull(ThemeMode.fromJson("blue"))
    }

    @Test
    fun eq_presets_and_clamp() {
        assertEquals(7, EQ_PRESETS.size)
        assertEquals("flat", EQ_PRESETS.first().id)
        assertEquals("bass_boost", eqPreset("bass_boost")?.id)
        assertNull(eqPreset("nope"))
        assertEquals(12.0, clampEqGain(99.0), 0.0)
        assertEquals(-12.0, clampEqGain(-99.0), 0.0)
        assertEquals(0.0, clampEqGain(Double.NaN), 0.0)
        assertEquals(0.0, clampEqGain(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(4.5, clampEqGain(4.5), 0.0)
        val normalized = normalizeEqGains(listOf(1.0))
        assertEquals(10, normalized.size)
        assertEquals(1.0, normalized[0], 0.0)
        assertEquals(0.0, normalized[9], 0.0)
    }

    // -----------------------------------------------------------------------
    // Settings.sanitized() (desktop `Settings::sanitize`)
    // -----------------------------------------------------------------------

    @Test
    fun sanitize_clamps_volume_and_eq() {
        assertEquals(1.0, Settings(volume = 1.7).sanitized().volume, 0.0)
        assertEquals(0.0, Settings(volume = -0.2).sanitized().volume, 0.0)
        assertEquals(0.8, Settings(volume = Double.NaN).sanitized().volume, 0.0)
        assertEquals(0.8, Settings(volume = Double.POSITIVE_INFINITY).sanitized().volume, 0.0)

        val gains = listOf(99.0, -99.0, Double.NaN, 4.5, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val sanitized = Settings(eqGainsDb = gains).sanitized()
        assertEquals(listOf(12.0, -12.0, 0.0, 4.5, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0), sanitized.eqGainsDb)

        // Wrong-sized gain lists are normalized to the fixed 10-band array.
        assertEquals(List(10) { 0.0 }, Settings(eqGainsDb = emptyList()).sanitized().eqGainsDb)
        assertEquals(10, Settings(eqGainsDb = List(12) { 1.0 }).sanitized().eqGainsDb.size)

        assertEquals("flat", Settings(eqPreset = "unknown").sanitized().eqPreset)
        assertEquals("custom", Settings(eqPreset = "custom").sanitized().eqPreset)
        assertEquals("rock", Settings(eqPreset = "rock").sanitized().eqPreset)
    }

    @Test
    fun sanitize_update_url_fails_closed() {
        // Plaintext rejected.
        val http = Settings(
            autoCheckUpdates = true,
            updateUrl = "http://updates.example.com/latest.json",
        ).sanitized()
        assertEquals("", http.updateUrl)
        assertFalse(http.autoCheckUpdates)

        // Removed legacy host rejected (case-insensitive).
        val legacy = Settings(
            autoCheckUpdates = true,
            updateUrl = "https://updates.tuneunseal.app/latest.json",
        ).sanitized()
        assertEquals("", legacy.updateUrl)
        assertFalse(legacy.autoCheckUpdates)
        val legacyUpper = Settings(
            autoCheckUpdates = true,
            updateUrl = "https://UPDATES.TUNEUNSEAL.APP/latest.json",
        ).sanitized()
        assertEquals("", legacyUpper.updateUrl)

        // Garbage / missing host rejected.
        assertEquals("", Settings(updateUrl = "not a url").sanitized().updateUrl)
        assertEquals("", Settings(updateUrl = "https://").sanitized().updateUrl)
        assertEquals("", Settings(updateUrl = "ftp://example.com/x.json").sanitized().updateUrl)

        // Explicit HTTPS kept (trimmed) and auto checks stay enabled.
        val https = Settings(
            autoCheckUpdates = true,
            updateUrl = "  https://updates.example.com/latest.json  ",
        ).sanitized()
        assertEquals("https://updates.example.com/latest.json", https.updateUrl)
        assertTrue(https.autoCheckUpdates)

        // Empty URL always disables automatic checks.
        val empty = Settings(autoCheckUpdates = true, updateUrl = "   ").sanitized()
        assertEquals("", empty.updateUrl)
        assertFalse(empty.autoCheckUpdates)

        assertTrue(isValidHttpsUrl("https://example.com/x"))
        assertFalse(isValidHttpsUrl("http://example.com/x"))
        assertTrue(isValidUpdateUrl("https://updates.example.com/latest.json"))
        assertFalse(isValidUpdateUrl("https://updates.tuneunseal.app/latest.json"))
    }

    @Test
    fun sanitize_speed_limit_sources_download_dir_and_plugins() {
        assertEquals(1.0, Settings(playbackSpeed = 3.0).sanitized().playbackSpeed, 0.0)
        assertEquals(1.5, Settings(playbackSpeed = 1.5).sanitized().playbackSpeed, 0.0)
        assertEquals(5, Settings(onlineLimit = 1).sanitized().onlineLimit)
        assertEquals(50, Settings(onlineLimit = 999).sanitized().onlineLimit)
        assertEquals(20, Settings(onlineLimit = 20).sanitized().onlineLimit)
        assertEquals(5, clampOnlineLimit(Int.MIN_VALUE))
        assertEquals(50, clampOnlineLimit(Int.MAX_VALUE))

        // Selection unset: stored sources are cleared and all available sources
        // are effective.
        val unset = Settings(
            onlineSources = listOf("alpha", "beta"),
            onlineSourcesSet = false,
        ).sanitized()
        assertTrue(unset.onlineSources.isEmpty())
        assertFalse(unset.onlineSourcesSet)
        assertEquals(listOf("alpha", "beta"), unset.onlineSelectedSourcesFor(listOf("alpha", "beta")))

        // Selection set: trimmed, empties dropped, deduplicated, order kept.
        val set = Settings(
            onlineSources = listOf(" delta ", "alpha", "", "unknown", "alpha"),
            onlineSourcesSet = true,
        )
        val sanitizedSet = set.sanitized()
        assertTrue(sanitizedSet.onlineSourcesSet)
        assertEquals(listOf("delta", "alpha", "unknown"), sanitizedSet.onlineSources)
        val available = listOf("alpha", "beta", "gamma", "delta", "epsilon")
        // Effective selection filters to available plugins in available order.
        assertEquals(listOf("alpha", "delta"), sanitizedSet.onlineSelectedSourcesFor(available))
        assertTrue(sanitizedSet.isOnlineSourceSelected("delta", available))
        assertFalse(sanitizedSet.isOnlineSourceSelected("beta", available))

        // Toggling everything off persists as an explicit empty selection.
        var toggled = set.sanitized()
        toggled = toggled.toggledOnlineSource("alpha", false, available)
        toggled = toggled.toggledOnlineSource("delta", false, available)
        toggled = toggled.toggledOnlineSource("unknown", true, available)
        assertTrue(toggled.onlineSourcesSet)
        assertTrue(toggled.onlineSelectedSourcesFor(available).isEmpty())

        // Re-checking sources keeps deterministic available order.
        toggled = toggled.toggledOnlineSource("delta", true, available)
        toggled = toggled.toggledOnlineSource("beta", true, available)
        assertEquals(listOf("beta", "delta"), toggled.onlineSelectedSourcesFor(available))

        // Unknown toggles are ignored.
        val ignored = Settings().toggledOnlineSource("unknown", true, available)
        assertEquals(Settings(), ignored)
        assertEquals(33, Settings().withOnlineLimit(33).onlineLimit)
        assertEquals(50, Settings().withOnlineLimit(1000).onlineLimit)

        // Download dir: absolute kept (trimmed), relative/blank cleared.
        assertEquals(
            "/storage/emulated/0/Download/TuneUnseal",
            Settings(downloadDir = "  /storage/emulated/0/Download/TuneUnseal  ").sanitized().downloadDir,
        )
        assertEquals("", Settings(downloadDir = "relative/path").sanitized().downloadDir)
        assertEquals("", Settings(downloadDir = "   ").sanitized().downloadDir)
        assertTrue(isAbsoluteDownloadDir("/storage/emulated/0/Download"))
        assertFalse(isAbsoluteDownloadDir("Download"))
        assertFalse(isAbsoluteDownloadDir(""))

        // M5: SAF tree URIs are accepted as custom download directories.
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FTuneUnseal"
        assertTrue(isSafTreeUri(treeUri))
        assertTrue(isAbsoluteDownloadDir(treeUri))
        assertEquals(treeUri, Settings(downloadDir = "  $treeUri  ").sanitized().downloadDir)
        assertTrue(Settings().withDownloadDir(treeUri).downloadDir == treeUri)
        assertEquals("", Settings().withDownloadDir("  ").downloadDir)
        assertTrue(Settings(downloadDir = treeUri).withDownloadDir("").downloadDir.isEmpty())

        assertFalse(isSafTreeUri(""))
        assertFalse(isSafTreeUri("content://"))
        assertFalse(isSafTreeUri("content://authority/"))
        assertFalse(isSafTreeUri("content://authority/tree/"))
        assertFalse(isSafTreeUri("content:///tree/primary%3ADownload"))
        assertFalse(isSafTreeUri("https://example.com/tree/primary"))
        assertFalse(isSafTreeUri("content://authority/tree/primary%3ADownload?x=1"))
        assertFalse(isSafTreeUri("content://authority/tree/primary%3ADownload#f"))
        assertFalse(isSafTreeUri("content://authority/tree/.."))
        assertFalse(isSafTreeUri("content://authority/tree/primary bad"))
        assertFalse(isSafTreeUri("content://authority/document/primary%3ADownload%2FTuneUnseal"))
        assertFalse(isAbsoluteDownloadDir("content://authority/tree/"))

        // Disabled plugins: trim, drop invalid IDs, sort and deduplicate.
        val plugins = Settings(
            disabledPlugins = listOf(" beta.two ", "alpha.one", "INVALID", "alpha.one", "a"),
        ).sanitized()
        assertEquals(listOf("alpha.one", "beta.two"), plugins.disabledPlugins)
        assertFalse(plugins.isPluginEnabled("alpha.one"))
        assertTrue(plugins.isPluginEnabled("gamma.three"))

        val disabled = Settings().withPluginEnabled("sample.plugin", false)
        assertEquals(listOf("sample.plugin"), disabled.disabledPlugins)
        assertFalse(disabled.isPluginEnabled("sample.plugin"))
        val enabled = disabled.withPluginEnabled("sample.plugin", true)
        assertTrue(enabled.disabledPlugins.isEmpty())
        assertTrue(enabled.isPluginEnabled("sample.plugin"))
    }

    @Test
    fun dsp_settings_sanitize_and_apply() {
        val dsp = DspSettings(
            eqEnabled = true,
            eqPreset = "unknown",
            eqGainsDb = listOf(20.0, -20.0, Double.NaN),
            loudnessEnabled = true,
        )
        val sanitized = dsp.sanitized()
        // Preset is recomputed from the sanitized gains; these gains match no
        // built-in preset, so the stale "unknown" id becomes "custom".
        assertEquals("custom", sanitized.eqPreset)
        assertEquals(10, sanitized.eqGainsDb.size)
        assertEquals(12.0, sanitized.eqGainsDb[0], 0.0)
        assertEquals(-12.0, sanitized.eqGainsDb[1], 0.0)
        assertEquals(0.0, sanitized.eqGainsDb[2], 0.0)
        assertTrue(sanitized.eqEffective())

        // A mismatched built-in preset id is corrected from the gains:
        // flat gains -> flat; rock gains with a stale flat id -> rock.
        assertEquals("flat", DspSettings(eqPreset = "rock").sanitized().eqPreset)
        val rock = eqPreset("rock")!!.gainsDb
        assertEquals("rock", DspSettings(eqPreset = "flat", eqGainsDb = rock).sanitized().eqPreset)
        assertEquals("rock", DspSettings(eqPreset = "rock", eqGainsDb = rock).sanitized().eqPreset)
        assertEquals("flat", DspSettings(eqPreset = "flat").sanitized().eqPreset)

        val flat = DspSettings(eqGainsDb = List(10) { 0.0 })
        assertFalse(flat.eqEffective())
        assertFalse(flat.copy(eqEnabled = false, eqGainsDb = List(10) { 1.0 }).eqEffective())

        val applied = Settings().applyDsp(dsp)
        assertEquals("custom", applied.eqPreset)
        assertEquals(12.0, applied.eqGainsDb[0], 0.0)
        assertTrue(applied.loudnessEnabled)
        assertEquals(Settings().dsp(), Settings().applyDsp(Settings().dsp()).dsp())
    }

    // -----------------------------------------------------------------------
    // Track / queue / grouping helpers
    // -----------------------------------------------------------------------

    private fun track(
        id: String,
        title: String,
        artist: String = "",
        album: String = "",
        durationMs: Long = 1000L,
    ) = Track(
        id = id,
        path = "/storage/emulated/0/Music/$id.mp3",
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        format = "mp3",
        coverPath = null,
        lyrics = null,
        addedAtMs = 0L,
    )

    @Test
    fun track_to_queue_item_copies_metadata() {
        val t = track("t1", "Title", "Artist", "Album", 5000L).copy(coverPath = "/c.jpg", lyrics = "[00:01]x")
        val q = t.toQueueItem()
        assertEquals("t1", q.id)
        assertEquals("Title", q.title)
        assertEquals("Artist", q.artist)
        assertEquals("Album", q.album)
        assertEquals(t.path, q.path)
        assertEquals(5000L, q.durationMs)
        assertNull(q.sourceLabel)
        assertEquals("/cache/remote/t1.m4a", t.toQueueItem("/cache/remote/t1.m4a").path)
        assertEquals("未知歌手", track("t2", "T").displayArtist())
        assertEquals("未知专辑", track("t2", "T").displayAlbum())
        assertEquals("Artist", track("t2", "T", artist = "Artist").displayArtist())
        assertEquals("Album", track("t2", "T", album = "Album").displayAlbum())
    }

    @Test
    fun album_and_artist_views_skip_blank_and_sort_by_name() {
        val tracks = listOf(
            track("1", "A", artist = "Beta", album = "Zeta"),
            track("2", "B", artist = "Alpha", album = "Alpha Album"),
            track("3", "C", artist = "Beta", album = "Zeta"),
            track("4", "D", artist = "", album = ""),
        )
        val albums = buildAlbumViews(tracks)
        assertEquals(listOf("Alpha Album", "Zeta"), albums.map { it.name })
        val zeta = albums[1]
        assertEquals("Beta", zeta.artist)
        assertEquals(2, zeta.trackCount)
        assertEquals(listOf("1", "3"), zeta.tracks.map { it.id })

        val artists = buildArtistViews(tracks)
        assertEquals(listOf("Alpha", "Beta"), artists.map { it.name })
        assertEquals(2, artists[1].trackCount)
        assertEquals("A", artists[0].initial)
        assertEquals("B", artists[1].initial)

        // Album with blank artist shows the unknown-artist label.
        val blankAlbumArtist = buildAlbumViews(listOf(track("5", "E", album = "Solo"))).single()
        assertEquals("未知歌手", blankAlbumArtist.displayArtist)
    }

    @Test
    fun audio_extensions_classify_plain_and_encrypted() {
        assertTrue(isPlainAudioExtension("mp3"))
        assertTrue(isPlainAudioExtension(".FLAC"))
        assertTrue(isPlainAudioExtension(" aiff "))
        assertTrue(isSupportedExtension("m4a"))
        assertFalse(isPlainAudioExtension("ncm"))
        assertFalse(isSupportedExtension("ncm"))
        assertTrue(isEncryptedAudioExtension("ncm"))
        assertTrue(isEncryptedAudioExtension(".QMC0"))
        assertTrue(isEncryptedAudioExtension("mflac512"))
        assertTrue(isEncryptedAudioExtension("mgg1"))
        assertFalse(isEncryptedAudioExtension("mp3"))
        assertFalse(isEncryptedAudioExtension("mggt"))
        assertEquals(11, PLAIN_AUDIO_EXTENSIONS.size)
    }

    @Test
    fun lyric_offset_rejects_beyond_clamp() {
        assertEquals(500L, clampLyricOffset(500L))
        assertEquals(10_000L, clampLyricOffset(32_000L))
        assertEquals(-10_000L, clampLyricOffset(-32_000L))
        assertEquals(-10_000L, clampLyricOffset(Long.MIN_VALUE))
        assertEquals(10_000L, clampLyricOffset(Long.MAX_VALUE))
        assertNotNull(eqPreset("pop"))
    }
}
