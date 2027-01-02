package com.janeluo.tuneunseal.online

/**
 * Pure start/stop and completion-notification policy for [OnlineDownloadService].
 *
 * `stopSelf(startId)` only stops the service when `startId` equals the most
 * recent id delivered to `onStartCommand`. Every overlapping enqueue increments
 * that id, so the service records each start and always stops with the latest
 * one instead of the id captured by the first start. Keeping the policy free of
 * Android types lets JVM unit tests cover overlapping starts, queue drain,
 * inactive starts and completion-notification dedupe.
 */
internal class OnlineDownloadServiceLifecycle {

    sealed interface StartDecision {
        /**
         * Queue is active: promote to foreground and start the state observer
         * only when [startObserver] is true (no observer is running yet).
         */
        data class Active(val startObserver: Boolean) : StartDecision

        /**
         * Queue is already inactive: skip foreground promotion (no one-shot
         * notification flash) and finish the service immediately.
         */
        data object Inactive : StartDecision
    }

    data class FinishDecision(
        val stopId: Int,
        /** Completion sequence to post now, or null when nothing new should be posted. */
        val notifyCompletionSequence: Long?,
    )

    /** Most recent start id delivered by `onStartCommand` (0 before the first start). */
    var latestStartId: Int = 0
        private set

    /** True while a queue-state observer is expected to be running. */
    var observing: Boolean = false
        private set

    private var lastCompletionSequence: Long? = null

    fun onStartCommand(startId: Int, active: Boolean): StartDecision {
        latestStartId = startId
        if (!active) return StartDecision.Inactive
        val startObserver = !observing
        observing = true
        return StartDecision.Active(startObserver)
    }

    /**
     * Foreground promotion failed: stop with the latest id and allow a later
     * start to observe again.
     */
    fun onForegroundStartFailed(): Int {
        observing = false
        return latestStartId
    }

    /**
     * Decide how to finish the service. A completion sequence is notified at
     * most once per service instance, even across repeated inactive starts or
     * denied notification permission (a denied completion is not posted
     * retroactively).
     */
    fun finish(completion: DownloadCompletion?, canPostNotifications: Boolean): FinishDecision {
        observing = false
        val sequence = completion?.sequence
        val isNew = sequence != null && sequence != lastCompletionSequence
        if (isNew) lastCompletionSequence = sequence
        return FinishDecision(
            stopId = latestStartId,
            notifyCompletionSequence = if (isNew && canPostNotifications) sequence else null,
        )
    }
}
