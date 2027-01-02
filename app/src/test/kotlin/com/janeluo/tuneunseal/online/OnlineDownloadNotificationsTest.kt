package com.janeluo.tuneunseal.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineDownloadNotificationsTest {

    @Test
    fun `active batch snapshot reports deterministic progress`() {
        val state = OnlineDownloadQueueState(
            active = true,
            queuedOrRunning = 2,
            batch = BatchProgress(
                id = 1,
                total = 4,
                done = 2,
                success = 1,
                failure = 1,
                coverWarnings = 1,
                active = true,
                firstError = "下载失败：HTTP 404",
                firstCoverWarning = "封面写入失败",
            ),
        )
        val snapshot = downloadNotificationSnapshot(state)
        assertTrue(snapshot.active)
        assertTrue(snapshot.batch)
        assertEquals(2, snapshot.done)
        assertEquals(4, snapshot.total)
        assertEquals(2, snapshot.runningOrQueued)
        assertEquals(1, snapshot.success)
        assertEquals(1, snapshot.failure)
        assertEquals(1, snapshot.coverWarnings)
        assertEquals("下载失败：HTTP 404", snapshot.firstError)
        assertEquals("封面写入失败", snapshot.firstCoverWarning)
        assertNull(snapshot.completion)
        assertEquals(0.5f, downloadNotificationProgress(snapshot)!!, 0.0001f)
    }

    @Test
    fun `active single download snapshot is indeterminate`() {
        val state = OnlineDownloadQueueState(active = true, singleActive = 1, queuedOrRunning = 2)
        val snapshot = downloadNotificationSnapshot(state)
        assertTrue(snapshot.active)
        assertFalse(snapshot.batch)
        assertEquals(2, snapshot.runningOrQueued)
        assertNull(downloadNotificationProgress(snapshot))
    }

    @Test
    fun `completed batch snapshot exposes last completion`() {
        val summary = BatchDownloadSummary(
            total = 3,
            success = 2,
            failure = 1,
            coverWarnings = 0,
            firstError = "下载失败：HTTP 500",
            firstCoverWarning = null,
        )
        val state = OnlineDownloadQueueState(
            active = false,
            batch = BatchProgress(
                id = 2,
                total = 3,
                done = 3,
                success = 2,
                failure = 1,
                coverWarnings = 0,
                active = false,
                firstError = "下载失败：HTTP 500",
            ),
            lastCompletion = DownloadCompletion.Batch(sequence = 7, summary = summary),
        )
        val snapshot = downloadNotificationSnapshot(state)
        assertFalse(snapshot.active)
        assertTrue(snapshot.batch)
        val completion = snapshot.completion as DownloadCompletion.Batch
        assertEquals(7, completion.sequence)
        assertEquals("下载失败：HTTP 500", completion.summary.firstError)
        assertNull(downloadNotificationProgress(downloadNotificationSnapshot(OnlineDownloadQueueState(active = true))))
    }

    @Test
    fun `completed single snapshot keeps file and cover warning`() {
        val state = OnlineDownloadQueueState(
            active = false,
            lastCompletion = DownloadCompletion.Single(
                sequence = 3,
                key = "src:1",
                title = "示例歌曲",
                fileName = "示例歌曲.mp3",
                error = null,
                coverWarning = "封面写入失败",
            ),
        )
        val snapshot = downloadNotificationSnapshot(state)
        assertFalse(snapshot.active)
        assertFalse(snapshot.batch)
        val completion = snapshot.completion as DownloadCompletion.Single
        assertEquals("示例歌曲.mp3", completion.fileName)
        assertEquals("封面写入失败", completion.coverWarning)
        assertNull(downloadNotificationProgress(snapshot))
    }
}
