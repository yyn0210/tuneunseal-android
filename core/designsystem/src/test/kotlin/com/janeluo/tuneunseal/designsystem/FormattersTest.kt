package com.janeluo.tuneunseal.designsystem

import com.janeluo.tuneunseal.designsystem.format.Formatters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneOffset

class FormattersTest {

    @Test
    fun formatDuration_covers_unknown_short_and_long() {
        assertEquals("--:--", Formatters.formatDuration(0L))
        assertEquals("--:--", Formatters.formatDuration(-1L))
        assertEquals("0:01", Formatters.formatDuration(1000L))
        assertEquals("3:25", Formatters.formatDuration(205_000L))
        assertEquals("59:59", Formatters.formatDuration(3_599_000L))
        assertEquals("1:00:00", Formatters.formatDuration(3_600_000L))
        assertEquals("1:02:03", Formatters.formatDuration(3_723_000L))
    }

    @Test
    fun totalDurationParts_splits_hours_and_minutes() {
        val zero = Formatters.totalDurationParts(0L)
        assertEquals(0L, zero.hours)
        assertEquals(0L, zero.minutes)
        val parts = Formatters.totalDurationParts((60L * 60L + 32L * 60L) * 1000L + 59_000L)
        assertEquals(1L, parts.hours)
        assertEquals(32L, parts.minutes)
        val negative = Formatters.totalDurationParts(-5000L)
        assertEquals(0L, negative.hours)
        assertEquals(0L, negative.minutes)
    }

    @Test
    fun formatDate_uses_utc_calendar_date() {
        // 2026-12-30T23:30:00Z
        val epoch = 1_798_673_400_000L
        assertEquals("2026-12-30", Formatters.formatDate(epoch, ZoneOffset.UTC))
        assertEquals("—", Formatters.formatDate(0L, ZoneOffset.UTC))
        assertEquals("—", Formatters.formatDate(-10L, ZoneOffset.UTC))
    }

    @Test
    fun extensionAndStem_handle_paths_and_hidden_files() {
        assertEquals("m3u8", Formatters.extensionOf("playlist.M3U8"))
        assertEquals("mp3", Formatters.extensionOf("content://docs/primary%3AMusic/a.mp3?x=1"))
        assertEquals("", Formatters.extensionOf("no-extension"))
        assertEquals("", Formatters.extensionOf(".hidden"))
        assertEquals("song", Formatters.stemOf("folder/song.flac"))
        assertEquals(".hidden", Formatters.stemOf(".hidden"))
        assertEquals("plain", Formatters.stemOf("plain"))
    }

    @Test
    fun formatBytes_formats_sizes_and_nulls() {
        assertNull(Formatters.formatBytes(null))
        assertNull(Formatters.formatBytes(-1L))
        assertEquals("512 B", Formatters.formatBytes(512L))
        assertEquals("1 KB", Formatters.formatBytes(1024L))
        assertEquals("1.5 MB", Formatters.formatBytes((1024L * 1024L * 3L) / 2L))
        assertEquals("2.00 GB", Formatters.formatBytes(2L * 1024L * 1024L * 1024L))
    }

    @Test
    fun resolveHistory_skips_missing_ids_and_preserves_order() {
        val map = mapOf("a" to 1, "b" to 2)
        assertEquals(listOf(2, 1), Formatters.resolveHistory(listOf("b", "missing", "a"), map))
        assertEquals(emptyList<Int>(), Formatters.resolveHistory(emptyList(), map))
    }
}
