package com.janeluo.tuneunseal.online

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineDownloadServiceLifecycleTest {

    private val directory = object : DownloadDirectory {
        override val displayName: String = "memory://downloads"
        override fun ensureReady() = Unit
        override fun createTempFile(): File = error("unused")
        override fun publish(tempFile: File, stem: String, ext: String): PublishedDownload =
            error("unused")
        override fun cleanupTemp(tempFile: File) = Unit
    }

    private fun track(id: String): OnlineTrack = OnlineTrack(
        sourceId = "com.example.src",
        id = id,
        title = "示例歌曲 $id",
        artist = "示例歌手",
        album = "示例专辑",
        durationMs = 180_000,
        format = "mp3",
        sizeBytes = 4_000_000,
    )

    private fun completion(sequence: Long): DownloadCompletion = DownloadCompletion.Single(
        sequence = sequence,
        key = "com.example.src:1",
        title = "示例歌曲",
        fileName = "示例歌曲.mp3",
        error = null,
        coverWarning = null,
    )

    @Test
    fun `overlapping active starts update the latest start id used to stop`() {
        val lifecycle = OnlineDownloadServiceLifecycle()
        assertEquals(
            OnlineDownloadServiceLifecycle.StartDecision.Active(startObserver = true),
            lifecycle.onStartCommand(startId = 1, active = true),
        )
        assertEquals(
            OnlineDownloadServiceLifecycle.StartDecision.Active(startObserver = false),
            lifecycle.onStartCommand(startId = 2, active = true),
        )
        assertEquals(
            OnlineDownloadServiceLifecycle.StartDecision.Active(startObserver = false),
            lifecycle.onStartCommand(startId = 3, active = true),
        )
        assertTrue(lifecycle.observing)
        val finish = lifecycle.finish(completion(7), canPostNotifications = true)
        assertEquals(3, finish.stopId)
        assertEquals(7L, finish.notifyCompletionSequence)
        assertFalse(lifecycle.observing)
    }

    @Test
    fun `completion notification is posted at most once per sequence`() {
        val lifecycle = OnlineDownloadServiceLifecycle()
        lifecycle.onStartCommand(startId = 1, active = true)
        val first = lifecycle.finish(completion(5), canPostNotifications = true)
        assertEquals(5L, first.notifyCompletionSequence)
        // Repeated finish with the same completion does not post again.
        val repeated = lifecycle.finish(completion(5), canPostNotifications = true)
        assertNull(repeated.notifyCompletionSequence)
        assertEquals(1, repeated.stopId)
        // A new completion sequence can be notified once.
        val next = lifecycle.finish(completion(6), canPostNotifications = true)
        assertEquals(6L, next.notifyCompletionSequence)
        val nextAgain = lifecycle.finish(completion(6), canPostNotifications = true)
        assertNull(nextAgain.notifyCompletionSequence)
    }

    @Test
    fun `denied completion notification is not posted retroactively`() {
        val lifecycle = OnlineDownloadServiceLifecycle()
        lifecycle.onStartCommand(startId = 1, active = true)
        val denied = lifecycle.finish(completion(9), canPostNotifications = false)
        assertNull(denied.notifyCompletionSequence)
        val later = lifecycle.finish(completion(9), canPostNotifications = true)
        assertNull(later.notifyCompletionSequence)
    }

    @Test
    fun `inactive start skips foreground and stops with that start id`() {
        val lifecycle = OnlineDownloadServiceLifecycle()
        assertEquals(
            OnlineDownloadServiceLifecycle.StartDecision.Inactive,
            lifecycle.onStartCommand(startId = 4, active = false),
        )
        val finish = lifecycle.finish(completion(1), canPostNotifications = true)
        assertEquals(4, finish.stopId)
        assertEquals(1L, finish.notifyCompletionSequence)
        // A later active start observes again after the inactive finish.
        assertEquals(
            OnlineDownloadServiceLifecycle.StartDecision.Active(startObserver = true),
            lifecycle.onStartCommand(startId = 5, active = true),
        )
    }

    @Test
    fun `foreground start failure stops with latest start id and resets observer`() {
        val lifecycle = OnlineDownloadServiceLifecycle()
        lifecycle.onStartCommand(startId = 1, active = true)
        lifecycle.onStartCommand(startId = 2, active = true)
        assertEquals(2, lifecycle.onForegroundStartFailed())
        assertFalse(lifecycle.observing)
        assertEquals(
            OnlineDownloadServiceLifecycle.StartDecision.Active(startObserver = true),
            lifecycle.onStartCommand(startId = 3, active = true),
        )
        assertEquals(3, lifecycle.finish(null, canPostNotifications = true).stopId)
    }

    @Test
    fun `overlapping enqueues then queue drain stops with the latest start id`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { item, _ ->
                    if (item.id == "a") {
                        started.complete(Unit)
                        gate.await()
                    }
                    DownloadOutcome(fileName = "${item.id}.mp3")
                },
                scope = scope,
            )
            val lifecycle = OnlineDownloadServiceLifecycle()
            assertTrue(queue.enqueueSingle(track("a"), directory))
            assertEquals(
                OnlineDownloadServiceLifecycle.StartDecision.Active(startObserver = true),
                lifecycle.onStartCommand(startId = 1, active = queue.state.value.active),
            )
            withTimeout(5_000) { started.await() }
            // Second enqueue while the first download is still running.
            assertTrue(queue.enqueueSingle(track("b"), directory))
            assertEquals(
                OnlineDownloadServiceLifecycle.StartDecision.Active(startObserver = false),
                lifecycle.onStartCommand(startId = 2, active = queue.state.value.active),
            )
            gate.complete(Unit)
            withTimeout(5_000) {
                while (queue.state.value.active) delay(10)
            }
            val completion = queue.state.value.lastCompletion
            assertNotNull(completion)
            val finish = lifecycle.finish(completion, canPostNotifications = true)
            assertEquals(2, finish.stopId)
            assertEquals(completion!!.sequence, finish.notifyCompletionSequence)
            // A subsequent inactive start stops with its own id and does not repost.
            assertEquals(
                OnlineDownloadServiceLifecycle.StartDecision.Inactive,
                lifecycle.onStartCommand(startId = 3, active = queue.state.value.active),
            )
            val afterInactive = lifecycle.finish(queue.state.value.lastCompletion, true)
            assertEquals(3, afterInactive.stopId)
            assertNull(afterInactive.notifyCompletionSequence)
        } finally {
            scope.cancel()
        }
    }
}
