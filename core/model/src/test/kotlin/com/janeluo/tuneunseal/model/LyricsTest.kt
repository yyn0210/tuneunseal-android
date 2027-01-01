package com.janeluo.tuneunseal.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTest {

    // Desktop `lyrics.rs::tests::parses_multiple_timestamps_and_sorts`
    @Test
    fun parses_multiple_timestamps_and_sorts() {
        val lrc = "[ti:Test]\n[00:10.50][00:20.125]Chorus\n[00:01.00]Intro\n[00:05]Verse\n[00:07.500]   \n[ar:Artist]\n"
        val lyrics = Lyrics.parse(lrc)
        val got = lyrics.lines.map { it.timestampMs to it.text }
        assertEquals(
            listOf(
                1_000L to "Intro",
                5_000L to "Verse",
                10_500L to "Chorus",
                20_125L to "Chorus",
            ),
            got,
        )
    }

    // Desktop `lyrics.rs::tests::active_line_boundaries`
    @Test
    fun active_line_boundaries() {
        val lyrics = Lyrics.parse("[00:01.00]A\n[00:02.50]B\n[00:04.00]C")
        assertNull(lyrics.activeLineAt(0))
        assertNull(lyrics.activeLineAt(999))
        assertEquals(0, lyrics.activeLineAt(1_000))
        assertEquals(0, lyrics.activeLineAt(2_499))
        assertEquals(1, lyrics.activeLineAt(2_500))
        assertEquals(2, lyrics.activeLineAt(4_000))
        assertEquals(2, lyrics.activeLineAt(1_000_000))
    }

    // Desktop `lyrics.rs::tests::plain_text_and_missing_tags_yield_empty`
    @Test
    fun plain_text_and_missing_tags_yield_empty() {
        val lyrics = Lyrics.parse("[ti:Only metadata]\nplain line\n[00:00.00]\n")
        assertTrue(lyrics.isEmpty())
        assertNull(lyrics.activeLineAt(100))
    }

    // Desktop `lyrics.rs::tests::same_timestamp_keeps_source_order`
    @Test
    fun same_timestamp_keeps_source_order() {
        val lyrics = Lyrics.parse("[00:01.00]first\n[00:01.000]second")
        assertEquals("first", lyrics.lines[0].text)
        assertEquals("second", lyrics.lines[1].text)
        assertEquals(1, lyrics.activeLineAt(1_000))
    }

    // Desktop `lyrics.rs::tests::malformed_timestamps_are_ignored`
    @Test
    fun malformed_timestamps_are_ignored() {
        val lyrics = Lyrics.parse("[00:61.00]bad\n[xx:yy]bad2\n[00:01.1234]bad3\n[00:02.00]ok")
        assertEquals(1, lyrics.lines.size)
        assertEquals("ok", lyrics.lines[0].text)
        assertEquals(2_000L, lyrics.lines[0].timestampMs)
    }

    // Desktop `lyrics.rs::tests::offset_shifts_active_line_and_clamps`
    @Test
    fun offset_shifts_active_line_and_clamps() {
        val lyrics = Lyrics.parse("[00:01.00]A\n[00:03.00]B\n[00:05.00]C")
        assertEquals(0, lyrics.activeLineAtWithOffset(1_000, 0))
        // Positive offset delays lyrics: at 3s with +1s we still see line A.
        assertEquals(0, lyrics.activeLineAtWithOffset(3_000, 1_000))
        assertEquals(1, lyrics.activeLineAtWithOffset(4_000, 1_000))
        // Negative offset advances lyrics: at 2s with -1s we show the 3s line.
        assertEquals(1, lyrics.activeLineAtWithOffset(2_000, -1_000))
        assertNull(lyrics.activeLineAtWithOffset(500, 1_000))
        assertEquals(LYRIC_OFFSET_MAX_MS, clampLyricOffset(99_000))
        assertEquals(LYRIC_OFFSET_MIN_MS, clampLyricOffset(-99_000))
    }

    @Test
    fun bom_metadata_tags_and_trailing_whitespace_are_handled() {
        val lrc = "\uFEFF[ar:Artist]\r\n[by:Someone]\r\n[offset:100]\r\n[00:00.5]  Hello  \r\n[al:Album]\r\n"
        val lyrics = Lyrics.parse(lrc)
        assertEquals(listOf(LyricLine(500, "Hello")), lyrics.lines)
    }

    @Test
    fun seek_target_round_trips_with_offset_lookup() {
        val lyrics = Lyrics.parse("[00:01.00]A\n[00:03.00]B\n[00:05.00]C")
        val timestamps = listOf(1_000L, 3_000L, 5_000L)
        for (offset in listOf(-1_000L, -500L, 0L, 500L, 1_000L)) {
            timestamps.forEachIndexed { index, timestamp ->
                val target = lyricSeekTarget(timestamp, offset)
                assertEquals(
                    "offset=$offset timestamp=$timestamp",
                    index,
                    lyrics.activeLineAtWithOffset(target, offset),
                )
            }
        }
    }

    @Test
    fun seek_target_and_offset_adjustment_clamp() {
        assertEquals(5_500L, lyricSeekTarget(5_000, 500))
        assertEquals(4_000L, lyricSeekTarget(5_000, -1_000))
        assertEquals(0L, lyricSeekTarget(200, -500))
        assertEquals(10_000L, adjustLyricOffset(9_800, 500))
        assertEquals(-10_000L, adjustLyricOffset(-9_800, -500))
        assertEquals(500L, adjustLyricOffset(0, 500))
    }

    @Test
    fun emphasis_and_offset_labels_match_desktop() {
        assertEquals(LyricLineEmphasis.ACTIVE, lyricLineEmphasis(3, 3))
        assertEquals(LyricLineEmphasis.ADJACENT, lyricLineEmphasis(2, 3))
        assertEquals(LyricLineEmphasis.ADJACENT, lyricLineEmphasis(4, 3))
        assertEquals(LyricLineEmphasis.DISTANT, lyricLineEmphasis(0, 3))
        assertEquals(LyricLineEmphasis.DISTANT, lyricLineEmphasis(3, null))
        assertEquals("0.0s", formatLyricOffsetSeconds(0))
        assertEquals("+0.5s", formatLyricOffsetSeconds(500))
        assertEquals("-1.0s", formatLyricOffsetSeconds(-1_000))
    }
}
