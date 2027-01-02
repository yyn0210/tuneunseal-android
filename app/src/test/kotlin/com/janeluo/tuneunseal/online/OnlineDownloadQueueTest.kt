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

class OnlineDownloadQueueTest {

    private val directory = object : DownloadDirectory {
        override val displayName: String = "memory://downloads"
        override fun ensureReady() = Unit
        override fun createTempFile(): File = error("unused")
        override fun publish(tempFile: File, stem: String, ext: String): PublishedDownload =
            error("unused")
        override fun cleanupTemp(tempFile: File) = Unit
    }

    private fun track(id: String, source: String = "com.example.src"): OnlineTrack = OnlineTrack(
        sourceId = source,
        id = id,
        title = "示例歌曲 $id",
        artist = "示例歌手",
        album = "示例专辑",
        durationMs = 180_000,
        format = "mp3",
        sizeBytes = 4_000_000,
    )

    @Test
    fun `single success records row fileName cover warning and completion`() = runBlocking {
        val done = CompletableDeferred<SingleDownloadResult>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { _, _ ->
                    DownloadOutcome(fileName = "示例歌曲.mp3", coverWarning = "embed failed")
                },
                scope = scope,
                onSingleComplete = { done.complete(it) },
            )
            val t = track("t1")
            assertTrue(queue.enqueueSingle(t, directory))
            val result = withTimeout(5_000) { done.await() }
            assertEquals("示例歌曲.mp3", result.outcome?.fileName)
            assertEquals("embed failed", result.outcome?.coverWarning)
            val state = queue.state.value
            assertEquals(DownloadTaskStatus.SUCCESS, state.rows[t.key()]?.status)
            assertEquals("示例歌曲.mp3", state.rows[t.key()]?.fileName)
            assertEquals("embed failed", state.rows[t.key()]?.coverWarning)
            val completion = state.lastCompletion as DownloadCompletion.Single
            assertEquals("示例歌曲.mp3", completion.fileName)
            assertEquals("embed failed", completion.coverWarning)
            assertTrue(!state.active)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `single failure records readable error and completion`() = runBlocking {
        val done = CompletableDeferred<SingleDownloadResult>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { _, _ -> throw OnlineException("HTTP 503") },
                scope = scope,
                onSingleComplete = { done.complete(it) },
            )
            val t = track("t1")
            queue.enqueueSingle(t, directory)
            val result = withTimeout(5_000) { done.await() }
            assertEquals("HTTP 503", result.error)
            val state = queue.state.value
            assertEquals(DownloadTaskStatus.FAILED, state.rows[t.key()]?.status)
            assertEquals("HTTP 503", state.rows[t.key()]?.message)
            val completion = state.lastCompletion as DownloadCompletion.Single
            assertEquals("HTTP 503", completion.error)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `single download dedupes same key while in flight`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val done = CompletableDeferred<SingleDownloadResult>()
        var calls = 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { _, _ ->
                    calls += 1
                    gate.await()
                    DownloadOutcome(fileName = "a.mp3")
                },
                scope = scope,
                onSingleComplete = { done.complete(it) },
            )
            val t = track("same")
            assertTrue(queue.enqueueSingle(t, directory))
            assertTrue(!queue.enqueueSingle(t, directory))
            gate.complete(Unit)
            withTimeout(5_000) { done.await() }
            assertEquals(1, calls)
            assertEquals(DownloadTaskStatus.SUCCESS, queue.state.value.rows[t.key()]?.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `batch caps concurrency at three and finishes all tracks`() = runBlocking {
        val tracks = (1..5).map { track("b$it") }
        val gates = tracks.associate { it.key() to CompletableDeferred<Unit>() }
        val started = java.util.Collections.synchronizedList(ArrayList<String>())
        val firstThree = CompletableDeferred<Unit>()
        val active = java.util.concurrent.atomic.AtomicInteger(0)
        val maxActive = java.util.concurrent.atomic.AtomicInteger(0)
        val done = CompletableDeferred<BatchDownloadSummary>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { t, _ ->
                    active.incrementAndGet()
                    maxActive.updateAndGet { max -> maxOf(max, active.get()) }
                    try {
                        started.add(t.key())
                        if (started.size == 3) firstThree.complete(Unit)
                        gates.getValue(t.key()).await()
                        DownloadOutcome(fileName = "${t.id}.mp3")
                    } finally {
                        active.decrementAndGet()
                    }
                },
                scope = scope,
                concurrency = 3,
                onBatchComplete = { done.complete(it) },
            )
            val outcome = queue.enqueueBatch(tracks, directory)
            assertEquals(BatchEnqueueOutcome.Accepted(accepted = 5, skipped = 0), outcome)
            withTimeout(5_000) { firstThree.await() }
            assertEquals(3, started.size)
            assertEquals(3, maxActive.get())
            gates.values.forEach { it.complete(Unit) }
            val summary = withTimeout(5_000) { done.await() }
            assertEquals(5, summary.total)
            assertEquals(5, summary.success)
            assertEquals(0, summary.failure)
            assertTrue(maxActive.get() <= 3)
            assertEquals(5, queue.state.value.rows.values.count { it.status == DownloadTaskStatus.SUCCESS })
            val batch = queue.state.value.batch
            assertNotNull(batch)
            assertEquals(false, batch!!.active)
            assertEquals(5, batch.done)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `batch isolates failures continues and reports summary and cover warnings`() = runBlocking {
        val tracks = listOf(track("ok1"), track("bad"), track("ok2"), track("cover"))
        val done = CompletableDeferred<BatchDownloadSummary>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { t, _ ->
                    when (t.id) {
                        "bad" -> throw OnlineException("下载失败：HTTP 404")
                        "cover" -> DownloadOutcome(fileName = "cover.mp3", coverWarning = "封面写入失败")
                        else -> DownloadOutcome(fileName = "${t.id}.mp3")
                    }
                },
                scope = scope,
                onBatchComplete = { done.complete(it) },
            )
            queue.enqueueBatch(tracks, directory)
            val summary = withTimeout(5_000) { done.await() }
            assertEquals(4, summary.total)
            assertEquals(3, summary.success)
            assertEquals(1, summary.failure)
            assertEquals(1, summary.coverWarnings)
            assertEquals("下载失败：HTTP 404", summary.firstError)
            assertEquals("封面写入失败", summary.firstCoverWarning)
            val rows = queue.state.value.rows
            assertEquals(DownloadTaskStatus.FAILED, rows[tracks[1].key()]?.status)
            assertEquals("下载失败：HTTP 404", rows[tracks[1].key()]?.message)
            assertEquals("封面写入失败", rows[tracks[3].key()]?.coverWarning)
            assertEquals(DownloadTaskStatus.SUCCESS, rows[tracks[2].key()]?.status)
            val completion = queue.state.value.lastCompletion as DownloadCompletion.Batch
            assertEquals(3, completion.summary.success)
            assertEquals(1, completion.summary.failure)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `batch dedupes duplicates and in flight tracks`() = runBlocking {
        val singleGate = CompletableDeferred<Unit>()
        val track2Gate = CompletableDeferred<Unit>()
        val singleDone = CompletableDeferred<SingleDownloadResult>()
        val batchDone = CompletableDeferred<BatchDownloadSummary>()
        val calls = java.util.Collections.synchronizedMap(HashMap<String, Int>())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { t, _ ->
                    calls.merge(t.key(), 1, Int::plus)
                    if (t.id == "a") singleGate.await() else track2Gate.await()
                    DownloadOutcome(fileName = "${t.id}.mp3")
                },
                scope = scope,
                onSingleComplete = { singleDone.complete(it) },
                onBatchComplete = { batchDone.complete(it) },
            )
            val a = track("a")
            val b = track("b")
            assertTrue(queue.enqueueSingle(a, directory))
            val outcome = queue.enqueueBatch(listOf(a, b, b), directory)
            assertEquals(BatchEnqueueOutcome.Accepted(accepted = 1, skipped = 2), outcome)
            singleGate.complete(Unit)
            withTimeout(5_000) { singleDone.await() }
            track2Gate.complete(Unit)
            val summary = withTimeout(5_000) { batchDone.await() }
            assertEquals(1, summary.total)
            assertEquals(1, summary.success)
            assertEquals(1, calls[a.key()])
            assertEquals(1, calls[b.key()])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `clearFinishedRows removes completed rows but keeps queued and running ones`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val done = CompletableDeferred<SingleDownloadResult>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { t, _ ->
                    if (t.id == "running") {
                        started.complete(Unit)
                        gate.await()
                    }
                    DownloadOutcome(fileName = "${t.id}.mp3")
                },
                scope = scope,
                onSingleComplete = { if (it.track.id == "running") done.complete(it) },
            )
            val finished = track("finished")
            val running = track("running")
            queue.enqueueSingle(finished, directory)
            // Wait until the first single completes.
            val deadline = System.currentTimeMillis() + 5_000
            while (queue.state.value.rows[finished.key()]?.status != DownloadTaskStatus.SUCCESS) {
                assertTrue("timed out waiting for finished row", System.currentTimeMillis() < deadline)
                Thread.sleep(10)
            }
            assertTrue(queue.enqueueSingle(running, directory))
            withTimeout(5_000) { started.await() }
            queue.clearFinishedRows()
            val rows = queue.state.value.rows
            assertEquals(null, rows[finished.key()])
            assertEquals(DownloadTaskStatus.RUNNING, rows[running.key()]?.status)
            gate.complete(Unit)
            withTimeout(5_000) { done.await() }
            assertEquals(DownloadTaskStatus.SUCCESS, queue.state.value.rows[running.key()]?.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `batch returns empty and all-in-flight outcomes and single reports false for duplicates`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val done = CompletableDeferred<SingleDownloadResult>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue = OnlineDownloadQueue(
                engine = OnlineDownloadEngine { _, _ ->
                    gate.await()
                    DownloadOutcome(fileName = "x.mp3")
                },
                scope = scope,
                onSingleComplete = { done.complete(it) },
            )
            assertEquals(BatchEnqueueOutcome.Empty, queue.enqueueBatch(emptyList(), directory))
            val t = track("only")
            assertTrue(queue.enqueueSingle(t, directory))
            assertEquals(BatchEnqueueOutcome.AllInFlight, queue.enqueueBatch(listOf(t), directory))
            assertTrue(!queue.enqueueSingle(t, directory))
            gate.complete(Unit)
            withTimeout(5_000) { done.await() }
            assertTrue(!queue.state.value.active)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `cancelling queue scope clears active batch pending keys and queued rows`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val queue = OnlineDownloadQueue(
            engine = OnlineDownloadEngine { t, _ ->
                // Whichever track gets the single permit first blocks here;
                // the other one stays queued behind the semaphore.
                started.complete(Unit)
                gate.await()
                DownloadOutcome(fileName = "${t.id}.mp3")
            },
            scope = scope,
            concurrency = 1,
        )
        val first = track("first")
        val second = track("second")
        assertEquals(
            BatchEnqueueOutcome.Accepted(accepted = 2, skipped = 0),
            queue.enqueueBatch(listOf(first, second), directory),
        )
        withTimeout(5_000) { started.await() }
        assertTrue(queue.state.value.active)
        scope.cancel()
        withTimeout(5_000) {
            while (queue.state.value.active) delay(10)
        }
        val state = queue.state.value
        assertFalse("state should be inactive: $state", state.active)
        assertEquals(false, state.batch?.active)
        assertNull(state.lastCompletion)
        assertTrue("rows should be empty: ${state.rows}", state.rows.isEmpty())
        assertEquals(0, state.queuedOrRunning)
    }

    @Test
    fun `enqueue on a cancelled scope does not leave the queue active`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.cancel()
        val queue = OnlineDownloadQueue(
            engine = OnlineDownloadEngine { _, _ -> error("must not run") },
            scope = scope,
        )
        // Single and batch both clean up synchronously recorded state when the
        // scope is already cancelled and the launched coroutine never runs.
        assertTrue(queue.enqueueSingle(track("single"), directory))
        withTimeout(5_000) {
            while (queue.state.value.active) delay(10)
        }
        assertFalse("state should be inactive: ${queue.state.value}", queue.state.value.active)
        assertTrue("rows should be empty: ${queue.state.value.rows}", queue.state.value.rows.isEmpty())
        assertEquals(
            BatchEnqueueOutcome.Accepted(accepted = 1, skipped = 0),
            queue.enqueueBatch(listOf(track("batch")), directory),
        )
        withTimeout(5_000) {
            while (queue.state.value.active) delay(10)
        }
        assertFalse(queue.state.value.active)
        assertEquals(false, queue.state.value.batch?.active)
        assertTrue("rows should be empty: ${queue.state.value.rows}", queue.state.value.rows.isEmpty())
        assertEquals(0, queue.state.value.queuedOrRunning)
    }
}
