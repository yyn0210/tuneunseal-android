package com.janeluo.tuneunseal.online

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Download execution abstraction (production: [OnlineService]; tests: fakes). */
fun interface OnlineDownloadEngine {
    suspend fun download(track: OnlineTrack, directory: DownloadDirectory): DownloadOutcome
}

enum class DownloadTaskStatus { QUEUED, RUNNING, SUCCESS, FAILED }

data class DownloadRowState(
    val status: DownloadTaskStatus,
    val message: String? = null,
    val fileName: String? = null,
    val coverWarning: String? = null,
)

data class BatchProgress(
    val id: Long,
    val total: Int,
    val done: Int,
    val success: Int,
    val failure: Int,
    val coverWarnings: Int,
    val active: Boolean,
    val firstError: String? = null,
    val firstCoverWarning: String? = null,
)

/** Completion summary used by the foreground service notification. */
sealed interface DownloadCompletion {
    val sequence: Long

    data class Single(
        override val sequence: Long,
        val key: String,
        val title: String,
        val fileName: String?,
        val error: String?,
        val coverWarning: String?,
    ) : DownloadCompletion

    data class Batch(
        override val sequence: Long,
        val summary: BatchDownloadSummary,
    ) : DownloadCompletion
}

data class OnlineDownloadQueueState(
    val active: Boolean = false,
    val rows: Map<String, DownloadRowState> = emptyMap(),
    /** Most recent batch (active or completed). */
    val batch: BatchProgress? = null,
    val singleActive: Int = 0,
    val queuedOrRunning: Int = 0,
    /** Most recent single/batch completion (kept until the next completion). */
    val lastCompletion: DownloadCompletion? = null,
)

data class SingleDownloadResult(
    val track: OnlineTrack,
    val outcome: DownloadOutcome?,
    val error: String?,
)

data class BatchDownloadSummary(
    val total: Int,
    val success: Int,
    val failure: Int,
    val coverWarnings: Int,
    val firstError: String?,
    val firstCoverWarning: String?,
)

sealed interface BatchEnqueueOutcome {
    /** Accepted [accepted] new tracks; [skipped] were already downloading or duplicated. */
    data class Accepted(val accepted: Int, val skipped: Int) : BatchEnqueueOutcome

    /** Every selected track is already downloading. */
    data object AllInFlight : BatchEnqueueOutcome

    data object Empty : BatchEnqueueOutcome
}

/**
 * App-scoped online download queue: per-batch concurrency cap (3 by default),
 * in-flight dedupe by `source_id:id`, row status map, batch counters and
 * completion callbacks. Failed tracks never abort the rest of a batch.
 */
class OnlineDownloadQueue(
    private val engine: OnlineDownloadEngine,
    private val scope: CoroutineScope,
    private val concurrency: Int = 3,
    private val onSingleComplete: (SingleDownloadResult) -> Unit = {},
    private val onBatchComplete: (BatchDownloadSummary) -> Unit = {},
) {
    private val lock = Any()
    private val inFlight = HashSet<String>()
    private val activeBatches = HashMap<Long, BatchProgress>()
    private val pendingByBatch = HashMap<Long, LinkedHashSet<String>>()
    private val rows = LinkedHashMap<String, DownloadRowState>()
    private var singleActive = 0
    private var queuedOrRunning = 0
    private val batchIds = AtomicLong(0)
    private val completionSeq = AtomicLong(0)
    private var latestBatchId: Long? = null
    private var lastFinishedBatch: BatchProgress? = null
    private var lastCompletion: DownloadCompletion? = null
    private val singleSemaphore = Semaphore(concurrency.coerceAtLeast(1))

    private val _state = MutableStateFlow(OnlineDownloadQueueState())
    val state: StateFlow<OnlineDownloadQueueState> = _state.asStateFlow()

    private fun publishLocked() {
        val active = singleActive > 0 || activeBatches.isNotEmpty() || queuedOrRunning > 0
        val batch = latestBatchId?.let { activeBatches[it] } ?: lastFinishedBatch
        _state.value = OnlineDownloadQueueState(
            active = active,
            rows = rows.toMap(),
            batch = batch,
            singleActive = singleActive,
            queuedOrRunning = queuedOrRunning,
            lastCompletion = lastCompletion,
        )
    }

    private fun errorMessage(error: Throwable): String =
        error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName

    /** Enqueue one download (single-track action). Returns false when already in flight. */
    fun enqueueSingle(track: OnlineTrack, directory: DownloadDirectory): Boolean {
        val key = track.key()
        synchronized(lock) {
            if (key in inFlight) return false
            inFlight.add(key)
            rows[key] = DownloadRowState(DownloadTaskStatus.QUEUED)
            singleActive += 1
            queuedOrRunning += 1
            publishLocked()
        }
        val job = scope.launch {
            var started = false
            try {
                singleSemaphore.withPermit {
                started = true
                markRunning(key)
                var outcome: DownloadOutcome? = null
                var error: String? = null
                try {
                    outcome = engine.download(track, directory)
                } catch (e: CancellationException) {
                    synchronized(lock) {
                        inFlight.remove(key)
                        singleActive = (singleActive - 1).coerceAtLeast(0)
                        queuedOrRunning = (queuedOrRunning - 1).coerceAtLeast(0)
                        publishLocked()
                    }
                    throw e
                } catch (e: Throwable) {
                    error = errorMessage(e)
                } finally {
                    if (outcome != null || error != null) {
                        synchronized(lock) {
                            rows[key] = if (outcome != null) {
                                DownloadRowState(
                                    status = DownloadTaskStatus.SUCCESS,
                                    fileName = outcome!!.fileName,
                                    coverWarning = outcome!!.coverWarning,
                                )
                            } else {
                                DownloadRowState(
                                    status = DownloadTaskStatus.FAILED,
                                    message = error,
                                )
                            }
                            inFlight.remove(key)
                            singleActive = (singleActive - 1).coerceAtLeast(0)
                            queuedOrRunning = (queuedOrRunning - 1).coerceAtLeast(0)
                            lastCompletion = DownloadCompletion.Single(
                                sequence = completionSeq.incrementAndGet(),
                                key = key,
                                title = track.title,
                                fileName = outcome?.fileName,
                                error = error,
                                coverWarning = outcome?.coverWarning,
                            )
                            publishLocked()
                        }
                    }
                }
                val result = SingleDownloadResult(track = track, outcome = outcome, error = error)
                onSingleComplete(result)
                }
            } catch (e: CancellationException) {
                if (!started) {
                    synchronized(lock) {
                        if (inFlight.remove(key)) {
                            rows.remove(key)
                            singleActive = (singleActive - 1).coerceAtLeast(0)
                            queuedOrRunning = (queuedOrRunning - 1).coerceAtLeast(0)
                            publishLocked()
                        }
                    }
                }
                throw e
            }
        }
        // A scope cancelled before the coroutine body runs still completes the
        // job with CancellationException; clean the synchronously recorded
        // in-flight state so the queue cannot stay active forever.
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                synchronized(lock) {
                    if (inFlight.remove(key)) {
                        rows.remove(key)
                        singleActive = (singleActive - 1).coerceAtLeast(0)
                        queuedOrRunning = (queuedOrRunning - 1).coerceAtLeast(0)
                        publishLocked()
                    }
                }
            }
        }
        return true
    }

    /** Enqueue a batch with its own queue capped at [concurrency] concurrent downloads. */
    fun enqueueBatch(tracks: List<OnlineTrack>, directory: DownloadDirectory): BatchEnqueueOutcome {
        if (tracks.isEmpty()) return BatchEnqueueOutcome.Empty
        val accepted = ArrayList<OnlineTrack>()
        val batchId: Long
        synchronized(lock) {
            val seen = HashSet<String>()
            var skipped = 0
            for (track in tracks) {
                val key = track.key()
                if (key in inFlight || key in seen) {
                    skipped += 1
                } else {
                    seen.add(key)
                    accepted.add(track)
                }
            }
            if (accepted.isEmpty()) return BatchEnqueueOutcome.AllInFlight
            batchId = batchIds.incrementAndGet()
            val pending = LinkedHashSet<String>()
            for (track in accepted) {
                val key = track.key()
                inFlight.add(key)
                rows[key] = DownloadRowState(DownloadTaskStatus.QUEUED)
                pending.add(key)
            }
            queuedOrRunning += accepted.size
            pendingByBatch[batchId] = pending
            activeBatches[batchId] = BatchProgress(
                id = batchId,
                total = accepted.size,
                done = 0,
                success = 0,
                failure = 0,
                coverWarnings = 0,
                active = true,
            )
            latestBatchId = batchId
            lastFinishedBatch = null
            publishLocked()
        }

        val job = scope.launch {
            val semaphore = Semaphore(concurrency.coerceAtLeast(1))
            coroutineScope {
                for (track in accepted) {
                    launch {
                        try {
                        semaphore.withPermit {
                            val key = track.key()
                            markRunning(key)
                            try {
                                val outcome = engine.download(track, directory)
                                synchronized(lock) {
                                    rows[key] = DownloadRowState(
                                        status = DownloadTaskStatus.SUCCESS,
                                        fileName = outcome.fileName,
                                        coverWarning = outcome.coverWarning,
                                    )
                                    updateBatchLocked(
                                        batchId,
                                        success = true,
                                        coverWarning = outcome.coverWarning,
                                    )
                                    finishBatchKeyLocked(batchId, key)
                                    publishLocked()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Throwable) {
                                val message = errorMessage(e)
                                synchronized(lock) {
                                    rows[key] = DownloadRowState(
                                        status = DownloadTaskStatus.FAILED,
                                        message = message,
                                    )
                                    updateBatchLocked(batchId, success = false, error = message)
                                    finishBatchKeyLocked(batchId, key)
                                    publishLocked()
                                }
                            }
                        }
                        } catch (e: CancellationException) {
                            // Parent scope cancellation: the job completion
                            // handler below cleans all remaining keys and the
                            // batch so activeBatches cannot stay active.
                            throw e
                        }
                    }
                }
            }
            val summary = synchronized(lock) {
                finishBatchLocked(batchId)
            }
            onBatchComplete(summary)
        }
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                synchronized(lock) {
                    abandonBatchLocked(batchId)
                }
            }
        }
        return BatchEnqueueOutcome.Accepted(
            accepted = accepted.size,
            skipped = tracks.size - accepted.size,
        )
    }

    /**
     * Reset finished inline download states (desktop clears inline download
     * states on a new search generation while running tasks keep writing).
     * Queued/running rows are preserved so active work stays visible.
     */
    fun clearFinishedRows() {
        synchronized(lock) {
            val iterator = rows.entries.iterator()
            while (iterator.hasNext()) {
                val status = iterator.next().value.status
                if (status == DownloadTaskStatus.SUCCESS || status == DownloadTaskStatus.FAILED) {
                    iterator.remove()
                }
            }
            publishLocked()
        }
    }

    private fun markRunning(key: String) {
        synchronized(lock) {
            if (rows[key]?.status == DownloadTaskStatus.QUEUED) {
                rows[key] = DownloadRowState(DownloadTaskStatus.RUNNING)
            }
            publishLocked()
        }
    }

    private fun updateBatchLocked(
        batchId: Long,
        success: Boolean,
        error: String? = null,
        coverWarning: String? = null,
    ) {
        val progress = activeBatches[batchId] ?: return
        activeBatches[batchId] = progress.copy(
            done = progress.done + 1,
            success = progress.success + if (success) 1 else 0,
            failure = progress.failure + if (success) 0 else 1,
            coverWarnings = progress.coverWarnings + if (success && coverWarning != null) 1 else 0,
            firstError = progress.firstError ?: error,
            firstCoverWarning = progress.firstCoverWarning ?: if (success) coverWarning else null,
        )
    }

    private fun finishBatchKeyLocked(batchId: Long, key: String) {
        inFlight.remove(key)
        queuedOrRunning = (queuedOrRunning - 1).coerceAtLeast(0)
        pendingByBatch[batchId]?.remove(key)
    }

    /**
     * Clean up a batch whose coroutine was cancelled (for example a process
     * level scope shutdown) so `activeBatches` cannot keep the queue and the
     * foreground service active. Cancellation is not a completion, so no
     * `lastCompletion` is recorded.
     */
    private fun abandonBatchLocked(batchId: Long) {
        val progress = activeBatches.remove(batchId)
        val pending = pendingByBatch.remove(batchId)
        if (pending != null) {
            for (key in pending) {
                if (inFlight.remove(key)) {
                    rows.remove(key)
                    queuedOrRunning = (queuedOrRunning - 1).coerceAtLeast(0)
                }
            }
        }
        if (progress != null && latestBatchId == batchId) {
            lastFinishedBatch = progress.copy(active = false)
        }
        if (progress != null || pending != null) {
            publishLocked()
        }
    }

    private fun finishBatchLocked(batchId: Long): BatchDownloadSummary {
        pendingByBatch.remove(batchId)
        val finished = activeBatches.remove(batchId) ?: BatchProgress(
            id = batchId,
            total = 0,
            done = 0,
            success = 0,
            failure = 0,
            coverWarnings = 0,
            active = false,
        )
        val completed = finished.copy(active = false)
        val summary = BatchDownloadSummary(
            total = completed.total,
            success = completed.success,
            failure = completed.failure,
            coverWarnings = completed.coverWarnings,
            firstError = completed.firstError,
            firstCoverWarning = completed.firstCoverWarning,
        )
        if (latestBatchId == batchId) {
            lastFinishedBatch = completed
        }
        lastCompletion = DownloadCompletion.Batch(
            sequence = completionSeq.incrementAndGet(),
            summary = summary,
        )
        publishLocked()
        return summary
    }
}
