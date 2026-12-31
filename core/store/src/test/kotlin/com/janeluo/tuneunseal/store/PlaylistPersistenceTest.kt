package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PlaylistPersistenceTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun newStore(): Store {
        val root = tempFolder.newFolder()
        return Store(File(root, "data"), File(root, "cache")).also { it.ensureDirs() }
    }

    @Test
    fun createRenameAddRemoveDeletePersistAcrossInstances() {
        val store = newStore()
        val created = store.createPlaylist("  我的歌单  ", createdAtMs = 100L)
        assertEquals("pl-1", created.id)
        assertEquals("我的歌单", created.name)
        assertEquals(100L, created.createdAtMs)
        assertEquals(emptyList<String>(), created.trackIds)

        val second = store.createPlaylist("Road Trip", createdAtMs = 200L)
        assertEquals("pl-2", second.id)

        // Persisted before reloading with a brand-new Store on the same directories.
        val reopened = Store(store.dataDir, store.cacheDir)
        assertEquals(listOf(created, second), reopened.loadPlaylists())

        assertTrue(reopened.addTrackToPlaylist(created.id, "t1"))
        assertTrue(reopened.addTrackToPlaylist(created.id, "t2"))
        assertFalse(reopened.addTrackToPlaylist(created.id, "t1"))
        assertEquals(listOf("t1", "t2"), Store(store.dataDir, store.cacheDir).loadPlaylists()[0].trackIds)

        val renamed = Store(store.dataDir, store.cacheDir).renamePlaylist(created.id, " 换名 ")
        assertEquals("换名", renamed.name)
        assertEquals(created.id, renamed.id)
        assertEquals(created.createdAtMs, renamed.createdAtMs)
        assertEquals(listOf("t1", "t2"), renamed.trackIds)
        // Order and siblings are preserved; deletion removes only the target.
        val afterRename = Store(store.dataDir, store.cacheDir).loadPlaylists()
        assertEquals(listOf("换名", "Road Trip"), afterRename.map { it.name })
        assertEquals(listOf("pl-1", "pl-2"), afterRename.map { it.id })

        assertTrue(Store(store.dataDir, store.cacheDir).removeTrackFromPlaylist("pl-1", "t1"))
        assertFalse(Store(store.dataDir, store.cacheDir).removeTrackFromPlaylist("pl-1", "missing"))
        assertEquals(listOf("t2"), Store(store.dataDir, store.cacheDir).loadPlaylists()[0].trackIds)

        assertTrue(Store(store.dataDir, store.cacheDir).deletePlaylist("pl-1"))
        assertFalse(Store(store.dataDir, store.cacheDir).deletePlaylist("pl-1"))
        val remaining = Store(store.dataDir, store.cacheDir).loadPlaylists()
        assertEquals(listOf("pl-2"), remaining.map { it.id })
        assertEquals("Road Trip", remaining.single().name)
        assertNoTempFiles(store.dataDir)
        assertTrue(File(store.dataDir, "playlists.json").exists())
    }

    @Test
    fun validationErrorsLeavePersistedFileUntouched() {
        val store = newStore()
        store.createPlaylist("Road Trip", createdAtMs = 1L)
        store.createPlaylist("Second", createdAtMs = 2L)
        val file = File(store.dataDir, "playlists.json")
        val before = file.readText(Charsets.UTF_8)

        assertEquals("歌单名称不能为空", expectThrows<CoreError.InvalidInput> {
            store.createPlaylist("   ", 2L)
        }.message)
        assertEquals("歌单名称不能超过 60 个字符", expectThrows<CoreError.InvalidInput> {
            store.createPlaylist("a".repeat(61), 2L)
        }.message)
        assertEquals("已存在同名歌单", expectThrows<CoreError.InvalidInput> {
            store.createPlaylist("  road trip ", 2L)
        }.message)
        assertEquals("已存在同名歌单", expectThrows<CoreError.InvalidInput> {
            store.renamePlaylist("pl-2", "  road trip ")
        }.message)
        assertEquals("歌单不存在：pl-404", expectThrows<CoreError.NotFound> {
            store.renamePlaylist("pl-404", "New")
        }.message)
        assertEquals("歌单不存在：pl-404", expectThrows<CoreError.NotFound> {
            store.addTrackToPlaylist("pl-404", "t1")
        }.message)
        assertEquals("歌单不存在：pl-404", expectThrows<CoreError.NotFound> {
            store.removeTrackFromPlaylist("pl-404", "t1")
        }.message)
        assertEquals(before, file.readText(Charsets.UTF_8))
        assertEquals(
            listOf(
                Playlist("pl-1", "Road Trip", emptyList(), 1L),
                Playlist("pl-2", "Second", emptyList(), 2L),
            ),
            store.loadPlaylists(),
        )

        // Rename may change only the case of the playlist's own name.
        val renamed = store.renamePlaylist("pl-1", "road trip")
        assertEquals("road trip", renamed.name)
        assertEquals(1L, renamed.createdAtMs)
        assertEquals(2, store.loadPlaylists().size)
        assertEquals("Second", store.loadPlaylists()[1].name)
    }

    @Test
    fun idAllocationUsesHighestPersistedSuffixPlusOne() {
        val store = newStore()
        store.savePlaylists(
            listOf(
                Playlist("pl-4", "A"),
                Playlist("custom", "B"),
                Playlist("pl-9", "C"),
            ),
        )
        val created = store.createPlaylist("Next", createdAtMs = 10L)
        assertEquals("pl-10", created.id)
        assertEquals(listOf("pl-4", "custom", "pl-9", "pl-10"), store.loadPlaylists().map { it.id })
    }

    @Test
    fun favoritesToggleAndHistoryRecordPersist() {
        val store = newStore()
        assertTrue(store.toggleFavorite("t1"))
        assertTrue(store.toggleFavorite("t2"))
        assertFalse(store.toggleFavorite("t1"))
        assertEquals(listOf("t2"), Store(store.dataDir, store.cacheDir).loadFavorites())

        for (i in 0 until 120) store.recordHistory("t$i")
        val history = Store(store.dataDir, store.cacheDir).loadHistory()
        assertEquals(100, history.size)
        assertEquals("t119", history.first())
        assertEquals("t20", history.last())
        store.recordHistory("t20")
        assertEquals("t20", Store(store.dataDir, store.cacheDir).loadHistory().first())
        assertEquals(100, Store(store.dataDir, store.cacheDir).loadHistory().size)
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun concurrentCreatePlaylistCallsNeverLoseUpdates() {
        val store = newStore()
        val threads = 6
        val perThread = 5
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        try {
            val futures = (0 until threads).map { t ->
                pool.submit {
                    start.await()
                    // Each thread uses its own Store instance, all pointing at the
                    // same data directory, to prove the lock is shared per directory.
                    val local = Store(store.dataDir, store.cacheDir)
                    try {
                        for (i in 0 until perThread) {
                            local.createPlaylist("Playlist-$t-$i", createdAtMs = (t * 100 + i).toLong())
                        }
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertTrue("unexpected errors: $errors", errors.isEmpty())
        val playlists = Store(store.dataDir, store.cacheDir).loadPlaylists()
        assertEquals(threads * perThread, playlists.size)
        assertEquals(playlists.size, playlists.map { it.id }.toSet().size)
        assertEquals((1..30).map { "pl-$it" }.toSet(), playlists.map { it.id }.toSet())
        assertEquals(playlists.size, playlists.map { it.name }.toSet().size)
        assertNoTempFiles(store.dataDir)
        // The file is still valid, pretty JSON.
        val text = File(store.dataDir, "playlists.json").readText(Charsets.UTF_8)
        assertTrue(text.startsWith("[\n  {\n    \"id\": \"pl-"))
    }

    @Test
    fun corruptPlaylistsFallBackToEmptyThenAllowCreatingAgain() {
        val store = newStore()
        store.createPlaylist("Old", 1L)
        File(store.dataDir, "playlists.json").writeText("{ not json", Charsets.UTF_8)
        assertEquals(emptyList<Playlist>(), store.loadPlaylists())
        assertTrue(File(store.dataDir, "playlists.json.corrupt").exists())
        assertEquals("{ not json", File(store.dataDir, "playlists.json.corrupt").readText())
        // After recovery ID allocation restarts at pl-1.
        val created = store.createPlaylist("Fresh", 2L)
        assertEquals("pl-1", created.id)
        assertEquals(listOf(created), store.loadPlaylists())
    }
}
