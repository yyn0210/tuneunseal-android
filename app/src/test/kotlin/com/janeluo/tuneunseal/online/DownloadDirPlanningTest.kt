package com.janeluo.tuneunseal.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadDirPlanningTest {

    @Test
    fun `default download dir uses MediaStore TuneUnseal on API 29 and newer`() {
        for (sdk in listOf(29, 33, 34, 36)) {
            val plan = planDownloadDir("", sdk, "/data/user/0/com.example/files")
            assertEquals(DownloadDirMode.MEDIA_STORE_DEFAULT, plan.mode)
            assertEquals("Download/TuneUnseal", plan.displayPath)
            assertNull(plan.treeUri)
            assertFalse(plan.customRequestedButIgnored)
        }
    }

    @Test
    fun `default download dir falls back to app private downloads on API 28`() {
        val plan = planDownloadDir("", 28, "/data/user/0/com.example/files/")
        assertEquals(DownloadDirMode.APP_PRIVATE_FALLBACK, plan.mode)
        assertEquals("/data/user/0/com.example/files/downloads", plan.displayPath)
        assertNull(plan.treeUri)
        assertFalse(plan.customRequestedButIgnored)
    }

    @Test
    fun `valid SAF tree uri selects custom mode and decodes display path`() {
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FTuneUnseal"
        val plan = planDownloadDir("  $treeUri  ", 34, "/data/user/0/com.example/files")
        assertEquals(DownloadDirMode.SAF_TREE, plan.mode)
        assertEquals(treeUri, plan.treeUri)
        assertEquals("Music/TuneUnseal", plan.displayPath)
        assertFalse(plan.customRequestedButIgnored)
    }

    @Test
    fun `SAF is honored on API 28 as well`() {
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FCustom"
        val plan = planDownloadDir(treeUri, 28, "/files")
        assertEquals(DownloadDirMode.SAF_TREE, plan.mode)
        assertEquals("Download/Custom", plan.displayPath)
    }

    @Test
    fun `invalid custom non SAF value is ignored and default is used`() {
        val api34 = planDownloadDir("/storage/emulated/0/Music", 34, "/files")
        assertEquals(DownloadDirMode.MEDIA_STORE_DEFAULT, api34.mode)
        assertEquals("Download/TuneUnseal", api34.displayPath)
        assertTrue(api34.customRequestedButIgnored)

        val api28 = planDownloadDir("relative/path", 28, "/files")
        assertEquals(DownloadDirMode.APP_PRIVATE_FALLBACK, api28.mode)
        assertEquals("/files/downloads", api28.displayPath)
        assertTrue(api28.customRequestedButIgnored)

        val garbage = planDownloadDir("https://example.com/tree/primary", 34, "/files")
        assertEquals(DownloadDirMode.MEDIA_STORE_DEFAULT, garbage.mode)
        assertTrue(garbage.customRequestedButIgnored)
    }

    @Test
    fun `decode SAF tree display handles missing colon and percent encoding`() {
        assertEquals(
            "Download/My Music",
            decodeSafTreeDisplay(
                "content://com.example.documents/tree/primary%3ADownload%2FMy%20Music",
            ),
        )
        assertEquals(
            "Backup/Music",
            decodeSafTreeDisplay(
                "content://com.example.documents/tree/1234-5678%3ABackup%2FMusic",
            ),
        )
        assertEquals(
            "plainFolder",
            decodeSafTreeDisplay("content://com.example.documents/tree/plainFolder"),
        )
        val noTree = "content://com.example.documents/root"
        assertEquals(noTree, decodeSafTreeDisplay(noTree))
    }

    @Test
    fun `audio mime maps extensions and normalizes case and dots`() {
        assertEquals("audio/mpeg", audioMimeForExt("mp3"))
        assertEquals("audio/mpeg", audioMimeForExt(".MP3"))
        assertEquals("audio/flac", audioMimeForExt("flac"))
        assertEquals("audio/mp4", audioMimeForExt("m4a"))
        assertEquals("audio/mp4", audioMimeForExt("mp4"))
        assertEquals("audio/ogg", audioMimeForExt("ogg"))
        assertEquals("audio/ogg", audioMimeForExt("oga"))
        assertEquals("audio/wav", audioMimeForExt("wav"))
        assertEquals("audio/aac", audioMimeForExt("aac"))
        assertEquals("audio/aiff", audioMimeForExt("aiff"))
        assertEquals("audio/ape", audioMimeForExt("ape"))
        assertEquals("application/octet-stream", audioMimeForExt("xyz"))
    }

    @Test
    fun `unique allocator appends numeric suffixes against existing and reserved names`() {
        val existing = mutableSetOf("Song.flac", "Song (1).flac")
        val allocator = UniqueDownloadNameAllocator { existing }
        assertEquals("Song (2).flac", allocator.allocate("Song", "flac"))
        assertEquals("Song (3).flac", allocator.allocate("Song", "flac"))
        // Existing names are re-queried on each allocation; reserved names stay
        // reserved even after the target set changes.
        existing.clear()
        assertEquals("Song.flac", allocator.allocate("Song", "flac"))
        assertEquals("Song (1).flac", allocator.allocate("Song", "flac"))
        assertEquals("Song (4).flac", allocator.allocate("Song", "flac"))
        allocator.release("Song (2).flac")
        assertEquals("Song (2).flac", allocator.allocate("Song", "flac"))
    }

    @Test
    fun `unique allocator tolerates failing existing-name probe`() {
        val allocator = UniqueDownloadNameAllocator { throw IllegalStateException("query failed") }
        assertEquals("Track.mp3", allocator.allocate("Track", "mp3"))
        assertEquals("Track (1).mp3", allocator.allocate("Track", "mp3"))
    }

    @Test
    fun `search generation tracker invalidates stale events`() {
        val tracker = SearchGenerationTracker()
        val first = tracker.begin()
        assertTrue(tracker.isCurrent(first))
        val second = tracker.begin()
        assertFalse(tracker.isCurrent(first))
        assertTrue(tracker.isCurrent(second))
        tracker.invalidate()
        assertFalse(tracker.isCurrent(second))
        val third = tracker.begin()
        assertTrue(tracker.isCurrent(third))
        assertFalse(tracker.isCurrent(second))
    }

    @Test
    fun `online queue item id is stable and namespaced`() {
        val track = track(source = "com.example.src", id = "track-42")
        assertEquals("online:com.example.src:track-42", onlineQueueItemId(track))
    }

    private fun track(source: String, id: String): OnlineTrack = OnlineTrack(
        sourceId = source,
        id = id,
        title = "示例歌曲",
        artist = "示例歌手",
        album = "示例专辑",
        durationMs = 180_000,
        format = "mp3",
        sizeBytes = 4_000_000,
    )
}
