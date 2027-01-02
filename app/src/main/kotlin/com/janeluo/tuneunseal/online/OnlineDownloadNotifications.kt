package com.janeluo.tuneunseal.online

/** Pure snapshot of download queue state consumed by the foreground notification. */
data class DownloadNotificationSnapshot(
    val active: Boolean,
    val batch: Boolean,
    val done: Int,
    val total: Int,
    val runningOrQueued: Int,
    val success: Int,
    val failure: Int,
    val coverWarnings: Int,
    val firstError: String?,
    val firstCoverWarning: String?,
    val completion: DownloadCompletion?,
)

fun downloadNotificationSnapshot(state: OnlineDownloadQueueState): DownloadNotificationSnapshot {
    val progress = state.batch
    if (state.active) {
        return DownloadNotificationSnapshot(
            active = true,
            batch = progress?.active == true,
            done = progress?.done ?: 0,
            total = progress?.total ?: 0,
            runningOrQueued = state.queuedOrRunning,
            success = progress?.success ?: 0,
            failure = progress?.failure ?: 0,
            coverWarnings = progress?.coverWarnings ?: 0,
            firstError = progress?.firstError,
            firstCoverWarning = progress?.firstCoverWarning,
            completion = null,
        )
    }
    return DownloadNotificationSnapshot(
        active = false,
        batch = progress != null,
        done = progress?.done ?: 0,
        total = progress?.total ?: 0,
        runningOrQueued = 0,
        success = progress?.success ?: 0,
        failure = progress?.failure ?: 0,
        coverWarnings = progress?.coverWarnings ?: 0,
        firstError = progress?.firstError,
        firstCoverWarning = progress?.firstCoverWarning,
        completion = state.lastCompletion,
    )
}

/** Progress fraction 0..1 for the batch notification; null means indeterminate. */
fun downloadNotificationProgress(snapshot: DownloadNotificationSnapshot): Float? =
    if (snapshot.batch && snapshot.total > 0) {
        (snapshot.done.toFloat() / snapshot.total.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }
