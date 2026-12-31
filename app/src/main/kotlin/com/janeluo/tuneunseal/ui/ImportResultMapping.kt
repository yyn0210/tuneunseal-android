package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.designsystem.model.ImportReason
import com.janeluo.tuneunseal.designsystem.model.ImportResultUi
import com.janeluo.tuneunseal.designsystem.model.ReasonCount
import com.janeluo.tuneunseal.library.M3uImportOutcome
import com.janeluo.tuneunseal.library.M3uSkipReason
import com.janeluo.tuneunseal.library.ScanIssue
import com.janeluo.tuneunseal.library.ScanIssueKind
import com.janeluo.tuneunseal.library.ScanReport
import com.janeluo.tuneunseal.library.ScanSkipReason

/**
 * Pure mapping from data-layer scan/M3U outcomes to the UI result panel model.
 * Consumes only structured fields (issue kinds and skip reason counts), never
 * message prefixes, so it is language-independent and JVM-testable.
 */
object ImportResultMapping {

    fun fromScan(id: Long, report: ScanReport): ImportResultUi {
        val encryptedSkip = report.skippedReasons[ScanSkipReason.ENCRYPTED_FORMAT] ?: 0
        val encryptedIssues = report.issues.count { it.kind == ScanIssueKind.ENCRYPTED_FORMAT }
        val encrypted = maxOf(encryptedSkip, encryptedIssues)
        val unsupportedExplicit = report.skippedReasons[ScanSkipReason.UNSUPPORTED_FORMAT] ?: 0
        val unexplainedSkip = (report.skipped - encrypted - unsupportedExplicit).coerceAtLeast(0)

        // Encrypted files are reported as skipped (and as an informational
        // issue for folders); they are not failures.
        val failures = report.issues.filterNot { it.kind == ScanIssueKind.ENCRYPTED_FORMAT }
        val missingIssues = failures.count { it.kind == ScanIssueKind.FILE_MISSING }
        val permission = failures.count { it.kind == ScanIssueKind.PERMISSION_DENIED }
        val otherFailures = failures.count {
            it.kind != ScanIssueKind.FILE_MISSING && it.kind != ScanIssueKind.PERMISSION_DENIED
        }
        // Single-file imports count missing/read-failed selections in `skipped`
        // as well as `issues` (desktop add_files semantics). Attribute those
        // skipped entries to their real reasons instead of "unsupported format".
        val skippedMissing = minOf(missingIssues, unexplainedSkip)
        val skippedReadFailed = minOf(otherFailures, unexplainedSkip - skippedMissing)
        val otherSkip = unexplainedSkip - skippedMissing - skippedReadFailed
        val skippedReasons = buildList {
            if (encrypted > 0) add(ReasonCount(ImportReason.ENCRYPTED_FORMAT, encrypted))
            if (unsupportedExplicit + otherSkip > 0) {
                add(ReasonCount(ImportReason.UNSUPPORTED_FORMAT, unsupportedExplicit + otherSkip))
            }
            if (skippedMissing > 0) add(ReasonCount(ImportReason.MISSING_FILE, skippedMissing))
            if (skippedReadFailed > 0) add(ReasonCount(ImportReason.READ_FAILED, skippedReadFailed))
        }
        val failureReasons = buildList {
            if (missingIssues > 0) add(ReasonCount(ImportReason.MISSING_FILE, missingIssues))
            if (permission > 0) add(ReasonCount(ImportReason.PERMISSION_DENIED, permission))
            if (otherFailures > 0) add(ReasonCount(ImportReason.READ_FAILED, otherFailures))
        }
        return ImportResultUi(
            id = id,
            kind = ImportResultUi.Kind.SCAN,
            imported = report.tracks.size,
            skipped = report.skipped,
            skippedReasons = skippedReasons,
            failed = failures.size,
            failureReasons = failureReasons,
        )
    }

    fun fromError(id: Long, kind: ImportResultUi.Kind, detail: String): ImportResultUi =
        ImportResultUi(
            id = id,
            kind = kind,
            isError = true,
            errorMessage = detail,
        )

    fun fromM3u(id: Long, outcome: M3uImportOutcome): ImportResultUi {
        val reasons = outcome.skippedReasons.map { (reason, count) ->
            ReasonCount(mapM3uReason(reason), count)
        }
        val trackCount = outcome.playlist.trackIds.size
        return ImportResultUi(
            id = id,
            kind = ImportResultUi.Kind.M3U,
            imported = trackCount,
            skipped = outcome.skipped,
            skippedReasons = reasons,
            failed = 0,
            playlistId = outcome.playlist.id,
            playlistName = outcome.playlist.name,
            playlistTrackCount = trackCount,
            newTrackCount = outcome.newTrackCount,
        )
    }

    fun mapM3uReason(reason: M3uSkipReason): ImportReason = when (reason) {
        M3uSkipReason.REMOTE_LINK -> ImportReason.REMOTE_LINK
        M3uSkipReason.WINDOWS_PATH -> ImportReason.WINDOWS_PATH
        M3uSkipReason.UNC_PATH -> ImportReason.UNC_PATH
        M3uSkipReason.POSIX_PATH -> ImportReason.POSIX_PATH
        M3uSkipReason.NOT_FOUND -> ImportReason.MISSING_FILE
        M3uSkipReason.UNSUPPORTED_FORMAT -> ImportReason.UNSUPPORTED_FORMAT
        M3uSkipReason.ENCRYPTED_FORMAT -> ImportReason.ENCRYPTED_FORMAT
        M3uSkipReason.READ_FAILED -> ImportReason.READ_FAILED
    }

    /** Map one structured scan issue kind to a result-panel failure reason. */
    @Suppress("unused")
    fun mapScanIssue(issue: ScanIssue): ImportReason = when (issue.kind) {
        ScanIssueKind.FILE_MISSING -> ImportReason.MISSING_FILE
        ScanIssueKind.PERMISSION_DENIED -> ImportReason.PERMISSION_DENIED
        ScanIssueKind.ENCRYPTED_FORMAT -> ImportReason.ENCRYPTED_FORMAT
        ScanIssueKind.UNSUPPORTED_FORMAT -> ImportReason.UNSUPPORTED_FORMAT
        ScanIssueKind.ROOT_MISSING,
        ScanIssueKind.READ_DIR_FAILED,
        ScanIssueKind.OTHER,
        -> ImportReason.READ_FAILED
    }
}
