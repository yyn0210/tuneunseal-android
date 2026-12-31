package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.designsystem.model.ImportReason
import com.janeluo.tuneunseal.designsystem.model.ImportResultUi
import com.janeluo.tuneunseal.library.M3uImportOutcome
import com.janeluo.tuneunseal.library.M3uSkipReason
import com.janeluo.tuneunseal.library.ScanReport
import com.janeluo.tuneunseal.model.LibraryData
import com.janeluo.tuneunseal.model.Playlist
import com.janeluo.tuneunseal.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportResultMappingTest {

    private fun track(id: String) = Track(
        id = id,
        path = "content://tree/$id.mp3",
        title = id,
        format = "mp3",
    )

    @Test
    fun scan_report_maps_skipped_and_failed_reasons() {
        val report = ScanReport(
            tracks = listOf(track("a"), track("b")),
            skipped = 5,
            errors = listOf(
                "不支持的加密音频格式：x.ncm",
                "不支持的加密音频格式：y.kgm",
                "文件不存在：z.mp3",
                "无法持久化文件访问权限：w.mp3",
                "读取音频标签失败：bad.mp3",
            ),
        )
        val ui = ImportResultMapping.fromScan(7L, report)
        assertEquals(7L, ui.id)
        assertEquals(ImportResultUi.Kind.SCAN, ui.kind)
        assertFalse(ui.isError)
        assertEquals(2, ui.imported)
        assertEquals(5, ui.skipped)
        assertEquals(3, ui.failed)
        val skipped = ui.skippedReasons.associate { it.reason to it.count }
        assertEquals(2, skipped[ImportReason.ENCRYPTED_FORMAT])
        // skipped total (5) minus encrypted (2) minus missing (1) minus permission (1) = 1 unsupported
        assertEquals(1, skipped[ImportReason.UNSUPPORTED_FORMAT])
        val failed = ui.failureReasons.associate { it.reason to it.count }
        assertEquals(1, failed[ImportReason.MISSING_FILE])
        assertEquals(1, failed[ImportReason.PERMISSION_DENIED])
        assertEquals(1, failed[ImportReason.READ_FAILED])
    }

    @Test
    fun scan_report_attributes_unexplained_skips_to_unsupported_format() {
        val report = ScanReport(tracks = emptyList(), skipped = 3, errors = emptyList())
        val ui = ImportResultMapping.fromScan(1L, report)
        assertEquals(0, ui.imported)
        assertEquals(3, ui.skipped)
        assertEquals(0, ui.failed)
        assertEquals(listOf(ImportReason.UNSUPPORTED_FORMAT to 3), ui.skippedReasons.map { it.reason to it.count })
        assertTrue(ui.failureReasons.isEmpty())
    }

    @Test
    fun scan_report_clamps_negative_remaining_skips() {
        val report = ScanReport(
            tracks = emptyList(),
            skipped = 0,
            errors = listOf("文件不存在：a.mp3", "文件不存在：b.mp3"),
        )
        val ui = ImportResultMapping.fromScan(2L, report)
        assertTrue(ui.skippedReasons.isEmpty())
        assertEquals(listOf(ImportReason.MISSING_FILE to 2), ui.failureReasons.map { it.reason to it.count })
        assertEquals(2, ui.failed)
    }

    @Test
    fun m3u_outcome_maps_playlist_counts_and_reasons() {
        val playlist = Playlist(id = "pl-1", name = "Mix", trackIds = listOf("a", "b", "c"))
        val outcome = M3uImportOutcome(
            playlist = playlist,
            library = LibraryData(tracks = listOf(track("a"), track("b"))),
            playlists = listOf(playlist),
            skipped = 4,
            newTrackCount = 2,
            skippedReasons = mapOf(
                M3uSkipReason.REMOTE_LINK to 1,
                M3uSkipReason.WINDOWS_PATH to 1,
                M3uSkipReason.UNC_PATH to 1,
                M3uSkipReason.NOT_FOUND to 1,
            ),
        )
        val ui = ImportResultMapping.fromM3u(3L, outcome)
        assertEquals(ImportResultUi.Kind.M3U, ui.kind)
        assertFalse(ui.isError)
        assertEquals(3, ui.imported)
        assertEquals(2, ui.newTrackCount)
        assertEquals(4, ui.skipped)
        assertEquals(0, ui.failed)
        assertEquals("pl-1", ui.playlistId)
        assertEquals("Mix", ui.playlistName)
        assertEquals(3, ui.playlistTrackCount)
        assertEquals(
            listOf(
                ImportReason.REMOTE_LINK to 1,
                ImportReason.WINDOWS_PATH to 1,
                ImportReason.UNC_PATH to 1,
                ImportReason.MISSING_FILE to 1,
            ),
            ui.skippedReasons.map { it.reason to it.count },
        )
    }

    @Test
    fun every_m3u_skip_reason_maps_to_a_distinct_import_reason() {
        val mapped = M3uSkipReason.entries.map { ImportResultMapping.mapM3uReason(it) }
        assertEquals(mapped.size, mapped.distinct().size)
        assertEquals(ImportReason.POSIX_PATH, ImportResultMapping.mapM3uReason(M3uSkipReason.POSIX_PATH))
        assertEquals(ImportReason.UNSUPPORTED_FORMAT, ImportResultMapping.mapM3uReason(M3uSkipReason.UNSUPPORTED_FORMAT))
        assertEquals(ImportReason.READ_FAILED, ImportResultMapping.mapM3uReason(M3uSkipReason.READ_FAILED))
    }

    @Test
    fun error_result_carries_kind_and_detail() {
        val scan = ImportResultMapping.fromError(11L, ImportResultUi.Kind.SCAN, "权限被拒绝")
        assertTrue(scan.isError)
        assertEquals("权限被拒绝", scan.errorMessage)
        assertEquals(ImportResultUi.Kind.SCAN, scan.kind)
        val m3u = ImportResultMapping.fromError(12L, ImportResultUi.Kind.M3U, "解析失败")
        assertTrue(m3u.isError)
        assertEquals(ImportResultUi.Kind.M3U, m3u.kind)
        assertEquals("解析失败", m3u.errorMessage)
        assertEquals(0, m3u.imported)
    }

    @Test
    fun encrypted_single_file_selection_shifts_unsupported_reason() {
        val base = ImportResultMapping.fromScan(
            1L,
            ScanReport(tracks = emptyList(), skipped = 3, errors = emptyList()),
        )
        assertEquals(
            listOf(ImportReason.UNSUPPORTED_FORMAT to 3),
            base.skippedReasons.map { it.reason to it.count },
        )
        val adjusted = ImportResultMapping.adjustEncryptedSelection(base, 2)
        val map = adjusted.skippedReasons.associate { it.reason to it.count }
        assertEquals(2, map[ImportReason.ENCRYPTED_FORMAT])
        assertEquals(1, map[ImportReason.UNSUPPORTED_FORMAT])
        assertEquals(3, adjusted.skipped)

        // More encrypted selections than skipped entries never creates counts.
        val clamped = ImportResultMapping.adjustEncryptedSelection(base, 5)
        val clampedMap = clamped.skippedReasons.associate { it.reason to it.count }
        assertEquals(3, clampedMap[ImportReason.ENCRYPTED_FORMAT])
        assertEquals(null, clampedMap[ImportReason.UNSUPPORTED_FORMAT])

        // Existing encrypted reason counter is merged; zero selection is a no-op.
        val withEncrypted = base.copy(
            skippedReasons = listOf(
                com.janeluo.tuneunseal.designsystem.model.ReasonCount(ImportReason.ENCRYPTED_FORMAT, 1),
                com.janeluo.tuneunseal.designsystem.model.ReasonCount(ImportReason.UNSUPPORTED_FORMAT, 2),
            ),
        )
        val merged = ImportResultMapping.adjustEncryptedSelection(withEncrypted, 1)
        assertEquals(2, merged.skippedReasons.first { it.reason == ImportReason.ENCRYPTED_FORMAT }.count)
        assertEquals(1, merged.skippedReasons.first { it.reason == ImportReason.UNSUPPORTED_FORMAT }.count)
        assertEquals(base, ImportResultMapping.adjustEncryptedSelection(base, 0))
    }
}
