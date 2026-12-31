package com.janeluo.tuneunseal.ui

import com.janeluo.tuneunseal.designsystem.model.ImportReason
import com.janeluo.tuneunseal.designsystem.model.ImportResultUi
import com.janeluo.tuneunseal.designsystem.model.ReasonCount
import com.janeluo.tuneunseal.library.M3uImportOutcome
import com.janeluo.tuneunseal.library.M3uSkipReason
import com.janeluo.tuneunseal.library.ScanReport

/**
 * Pure mapping from data-layer scan/M3U outcomes to the UI result panel model.
 * Kept free of Android types so it can be unit-tested on the JVM.
 */
object ImportResultMapping {

    private const val ENCRYPTED_MARKER = "加密音频格式"
    private const val MISSING_PREFIX = "文件不存在"
    private const val PERMISSION_PREFIX = "无法持久化文件访问权限"

    fun fromScan(id: Long, report: ScanReport): ImportResultUi {
        val encrypted = report.errors.count { it.contains(ENCRYPTED_MARKER) }
        val failures = report.errors.filterNot { it.contains(ENCRYPTED_MARKER) }
        val missing = failures.count { it.startsWith(MISSING_PREFIX) }
        val permission = failures.count { it.startsWith(PERMISSION_PREFIX) }
        val otherFailures = failures.size - missing - permission
        val otherSkip = (report.skipped - encrypted - missing - permission).coerceAtLeast(0)
        val skippedReasons = buildList {
            if (encrypted > 0) add(ReasonCount(ImportReason.ENCRYPTED_FORMAT, encrypted))
            if (otherSkip > 0) add(ReasonCount(ImportReason.UNSUPPORTED_FORMAT, otherSkip))
        }
        val failureReasons = buildList {
            if (missing > 0) add(ReasonCount(ImportReason.MISSING_FILE, missing))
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

    /**
     * Single-file import reports encrypted selections only as skipped counts
     * (the data layer does not add error messages for them). Shift up to
     * [encryptedSelected] skipped entries from UNSUPPORTED_FORMAT to
     * ENCRYPTED_FORMAT so the result panel names the accurate reason.
     */
    fun adjustEncryptedSelection(result: ImportResultUi, encryptedSelected: Int): ImportResultUi {
        if (encryptedSelected <= 0) return result
        val unsupported = result.skippedReasons.firstOrNull {
            it.reason == ImportReason.UNSUPPORTED_FORMAT
        } ?: return result
        val moved = minOf(encryptedSelected, unsupported.count)
        if (moved <= 0) return result
        val updated = result.skippedReasons.mapNotNull { item ->
            when (item.reason) {
                ImportReason.UNSUPPORTED_FORMAT -> {
                    val remaining = item.count - moved
                    if (remaining > 0) item.copy(count = remaining) else null
                }
                ImportReason.ENCRYPTED_FORMAT -> item
                else -> item
            }
        }.toMutableList()
        val existing = updated.indexOfFirst { it.reason == ImportReason.ENCRYPTED_FORMAT }
        if (existing >= 0) {
            updated[existing] = updated[existing].copy(count = updated[existing].count + moved)
        } else {
            updated.add(ReasonCount(ImportReason.ENCRYPTED_FORMAT, moved))
        }
        return result.copy(skippedReasons = updated)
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
        M3uSkipReason.READ_FAILED -> ImportReason.READ_FAILED
    }
}
