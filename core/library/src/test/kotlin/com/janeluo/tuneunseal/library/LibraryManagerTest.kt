package com.janeluo.tuneunseal.library

import com.janeluo.tuneunseal.model.CoreError
import com.janeluo.tuneunseal.model.Track
import com.janeluo.tuneunseal.store.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class LibraryManagerTest {

    private class FakeUriPermissions : UriPermissionController {
        val treeGrants = LinkedHashSet<String>()
        val documentGrants = LinkedHashSet<String>()
        val refusedDocuments = HashSet<String>()
        val releasedTrees = ArrayList<String>()
        val releasedDocuments = ArrayList<String>()

        override fun persistTreePermission(treeUri: String, requestWrite: Boolean): Boolean {
            treeGrants.add(treeUri)
            return true
        }

        val documentTakeCalls = ArrayList<String>()

        override fun persistDocumentPermission(documentUri: String): Boolean {
            documentTakeCalls.add(documentUri)
            if (documentUri in refusedDocuments) return false
            documentGrants.add(documentUri)
            return true
        }

        override fun releasePersistable(treeUri: String) {
            treeGrants.remove(treeUri)
            releasedTrees.add(treeUri)
        }

        override fun releaseDocumentPermission(documentUri: String) {
            documentGrants.remove(documentUri)
            releasedDocuments.add(documentUri)
        }

        override fun hasPersisted(uri: String): Boolean =
            uri in treeGrants || uri in documentGrants

        override fun hasPersistedWrite(uri: String): Boolean = uri in treeGrants

        override fun persistedRoots(): List<String> = treeGrants.toList()

        override fun persistedDocuments(): List<String> = documentGrants.toList()
    }

    private fun manager(
        io: FakeDocumentIo,
        permissions: FakeUriPermissions,
        store: Store,
    ): LibraryManager = LibraryManager(
        store = store,
        docIo = io,
        permissions = permissions,
        coverCache = CoverCache(store.coversDir),
        platformMetadata = null,
        clock = { 1_700_000_000_000L },
    )

    private fun newStore(): Store {
        val base = Files.createTempDirectory("tuneunseal-manager").toFile()
        return Store(File(base, "data"), File(base, "cache"))
    }

    @Test
    fun `import_files_persists_each_document_grant_and_keeps_single_file_on_rescan`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("files")
        val first = io.addFile(root, "a.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("A")))
        val second = io.addFile(root, "b.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("B")))
        val permissions = FakeUriPermissions()
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            val report = manager.importFiles(listOf(first, second)).get(5, TimeUnit.SECONDS)
            assertEquals(2, report.tracks.size)
            assertEquals(listOf(first, second), permissions.persistedDocuments())
            assertEquals(setOf(first, second), store.loadLibrary().tracks.map { it.path }.toSet())

            // Grants persist, so a later rescan keeps both single-file entries.
            val rescanned = manager.rescan().get(5, TimeUnit.SECONDS)
            assertEquals(2, rescanned.tracks.size)
            assertEquals(setOf(first, second), store.loadLibrary().tracks.map { it.path }.toSet())

            // Removing each single-file entry releases its persisted document grant.
            val library = store.loadLibrary()
            manager.removeFile(library.tracks.first { it.path == first }.id).get(5, TimeUnit.SECONDS)
            assertEquals(listOf(second), permissions.persistedDocuments())
            assertEquals(listOf(first), permissions.releasedDocuments)

            manager.removeFile(library.tracks.first { it.path == second }.id).get(5, TimeUnit.SECONDS)
            assertTrue(permissions.persistedDocuments().isEmpty())
            assertTrue(store.loadLibrary().tracks.isEmpty())
        } finally {
            manager.close()
        }
    }

    @Test
    fun `import_files_skips_and_reports_selection_whose_grant_is_refused`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("files")
        val allowed = io.addFile(root, "ok.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("OK")))
        val refused = io.addFile(root, "denied.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Denied")))
        val permissions = FakeUriPermissions().apply { refusedDocuments.add(refused) }
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            val report = manager.importFiles(listOf(allowed, refused)).get(5, TimeUnit.SECONDS)
            assertEquals(listOf(allowed), permissions.persistedDocuments())
            // A refused grant is a failure, not a skip: never double-count it.
            assertEquals(0, report.skipped)
            assertTrue(report.errors.contains("无法持久化文件访问权限：$refused"))
            assertEquals(
                listOf(ScanIssueKind.PERMISSION_DENIED),
                report.issues.map { it.kind },
            )
            assertEquals(listOf(allowed), report.tracks.map { it.path })
            assertEquals(listOf(allowed), store.loadLibrary().tracks.map { it.path })
        } finally {
            manager.close()
        }
    }

    @Test
    fun `add_and_remove_tree_persist_and_release_tree_grant_only`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("library")
        val file = io.addFile(root, "a.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("A")))
        val permissions = FakeUriPermissions()
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            val report = manager.addTree(root).get(5, TimeUnit.SECONDS)
            assertEquals(1, report.tracks.size)
            assertEquals(listOf(root), permissions.persistedRoots())
            assertTrue(permissions.persistedDocuments().isEmpty())

            // Removing a track under a root keeps the tree grant (it owns access).
            val trackId = store.loadLibrary().tracks.single().id
            assertEquals(trackIdForPath(file), trackId)
            manager.removeFile(trackId).get(5, TimeUnit.SECONDS)
            assertTrue(store.loadLibrary().tracks.isEmpty())
            assertEquals(listOf(root), permissions.persistedRoots())
            assertTrue(permissions.releasedDocuments.isEmpty())

            manager.removeTree(root).get(5, TimeUnit.SECONDS)
            assertEquals(listOf(root), permissions.releasedTrees)
            assertTrue(permissions.persistedRoots().isEmpty())
            assertTrue(store.loadLibrary().roots.isEmpty())
        } finally {
            manager.close()
        }
    }

    @Test
    fun `unsupported_and_encrypted_selections_are_not_persisted_or_read`() {
        val io = FakeDocumentIo()
        val root = io.makeRoot("files")
        val encrypted = io.addFile(root, "secret.mflac", "not-real".toByteArray())
        val text = io.addFile(root, "notes.txt", "hello".toByteArray())
        val permissions = FakeUriPermissions()
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            val report = manager.importFiles(listOf(encrypted, text)).get(5, TimeUnit.SECONDS)
            assertEquals(2, report.skipped)
            assertTrue(report.tracks.isEmpty())
            assertTrue(report.errors.isEmpty())
            assertTrue(permissions.persistedDocuments().isEmpty())
            assertTrue(permissions.documentTakeCalls.isEmpty())
            assertTrue(io.readCalls.isEmpty())
        } finally {
            manager.close()
        }
    }

    @Test
    fun `single_file_import_under_tree_reuses_tree_grant_and_releases_redundant_doc_grant`() {
        val io = FakeDocumentIo()
        val root = io.makeTreeRoot("library")
        val file = io.addFile(root, "song.mp3", AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Song")))
        val permissions = FakeUriPermissions().apply { documentGrants.add(file) }
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            manager.addTree(root).get(5, TimeUnit.SECONDS)
            assertTrue(permissions.persistedDocuments().contains(file))

            val report = manager.importFiles(listOf(file)).get(5, TimeUnit.SECONDS)
            assertEquals(1, report.tracks.size)
            assertEquals(0, report.skipped)
            assertTrue(permissions.persistedDocuments().isEmpty())
            assertTrue(file in permissions.releasedDocuments)
            assertEquals(listOf(root), permissions.persistedRoots())

            val trackId = store.loadLibrary().tracks.single().id
            manager.removeFile(trackId).get(5, TimeUnit.SECONDS)
            assertTrue(store.loadLibrary().tracks.isEmpty())
            assertEquals(listOf(root), permissions.persistedRoots())
        } finally {
            manager.close()
        }
    }

    @Test
    fun `editability_classifies_tree_grant_readonly_outside_missing_and_formats`() {
        val io = FakeDocumentIo()
        val treeRoot = io.makeTreeRoot("lib")
        val inTreeUri = io.addFile(
            treeRoot,
            "a.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("A")),
        )
        val outsideRoot = io.makeRoot("outside")
        val outsideUri = io.addFile(
            outsideRoot,
            "b.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("B")),
        )
        val permissions = FakeUriPermissions()
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            manager.addTree(treeRoot).get(5, TimeUnit.SECONDS)
            val inTree = store.loadLibrary().tracks.first { it.path == inTreeUri }
            assertEquals(TrackEditability.EDITABLE, manager.editability(inTree))

            // Same tree root without a persisted write grant -> read-only.
            permissions.treeGrants.clear()
            assertEquals(TrackEditability.READ_ONLY_GRANT, manager.editability(inTree))
            permissions.treeGrants.add(treeRoot)

            val outside = Track(
                id = "o1",
                path = outsideUri,
                title = "B",
                format = "mp3",
            )
            assertEquals(TrackEditability.NOT_IN_TREE, manager.editability(outside))
            assertEquals(TrackEditability.ENCRYPTED_FORMAT, manager.editability(outside.copy(format = "ncm")))
            assertEquals(TrackEditability.UNSUPPORTED_FORMAT, manager.editability(outside.copy(format = "aac")))
            assertEquals(
                TrackEditability.MISSING,
                manager.editability(outside.copy(path = "content://test/outside/document/gone.mp3")),
            )
        } finally {
            manager.close()
        }
    }

    @Test
    fun `inspect_track_reports_sidecar_embedded_none_size_and_source_label`() {
        val io = FakeDocumentIo()
        val treeRoot = io.makeTreeRoot("lib")
        val withSidecarUri = io.addFile(
            treeRoot,
            "song.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Song")),
        )
        io.addFile(treeRoot, "song.lrc", "[00:01.00]sidecar line".toByteArray(Charsets.UTF_8))
        val noLrcUri = io.addFile(
            treeRoot,
            "plain.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Plain")),
        )
        val singleRoot = io.makeRoot("single")
        val singleUri = io.addFile(
            singleRoot,
            "one.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("One")),
        )
        val permissions = FakeUriPermissions()
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            manager.addTree(treeRoot).get(5, TimeUnit.SECONDS)
            manager.importFiles(listOf(singleUri)).get(5, TimeUnit.SECONDS)
            val library = store.loadLibrary()
            val withSidecar = library.tracks.first { it.path == withSidecarUri }
            val inspectedSidecar = manager.inspectTrack(withSidecar.copy(lyrics = "embedded text"))
            assertEquals("song.mp3", inspectedSidecar.fileName)
            assertEquals("mp3", inspectedSidecar.format)
            assertTrue(inspectedSidecar.hasSidecarLrc)
            assertEquals(LyricsSource.SIDECAR_LRC, inspectedSidecar.lyricsSource)
            assertEquals("[00:01.00]sidecar line", inspectedSidecar.lyrics)
            assertEquals(io.bytesOf(withSidecarUri)!!.size.toLong(), inspectedSidecar.sizeBytes)
            assertTrue(inspectedSidecar.inTree)
            assertEquals("lib", inspectedSidecar.localSourceLabel)

            val plain = library.tracks.first { it.path == noLrcUri }
            val embedded = manager.inspectTrack(plain.copy(lyrics = "inline"))
            assertFalse(embedded.hasSidecarLrc)
            assertEquals(LyricsSource.EMBEDDED, embedded.lyricsSource)
            assertEquals("inline", embedded.lyrics)
            assertEquals("lib", embedded.localSourceLabel)

            val none = manager.inspectTrack(plain.copy(lyrics = null))
            assertEquals(LyricsSource.NONE, none.lyricsSource)
            assertEquals(null, none.lyrics)

            val single = library.tracks.first { it.path == singleUri }
            val inspectedSingle = manager.inspectTrack(single)
            assertFalse(inspectedSingle.inTree)
            assertEquals(null, inspectedSingle.localSourceLabel)
            assertEquals(io.bytesOf(singleUri)!!.size.toLong(), inspectedSingle.sizeBytes)
            assertEquals(LyricsSource.NONE, inspectedSingle.lyricsSource)
        } finally {
            manager.close()
        }
    }

    @Test
    fun `inspect_track_ignores_blank_sidecar_and_falls_back_to_embedded`() {
        val io = FakeDocumentIo()
        val treeRoot = io.makeTreeRoot("lib")
        val uri = io.addFile(
            treeRoot,
            "blank.mp3",
            AudioFixtures.mp3(id3 = AudioFixtures.standardId3Tag("Blank")),
        )
        io.addFile(treeRoot, "blank.lrc", "   \n".toByteArray(Charsets.UTF_8))
        val permissions = FakeUriPermissions()
        val store = newStore()
        val manager = manager(io, permissions, store)
        try {
            manager.addTree(treeRoot).get(5, TimeUnit.SECONDS)
            val track = store.loadLibrary().tracks.first { it.path == uri }
            val inspected = manager.inspectTrack(track.copy(lyrics = "embedded"))
            assertFalse(inspected.hasSidecarLrc)
            assertEquals(LyricsSource.EMBEDDED, inspected.lyricsSource)
            assertEquals("embedded", inspected.lyrics)
        } finally {
            manager.close()
        }
    }
}
