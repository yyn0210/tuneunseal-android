package com.janeluo.tuneunseal.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafPermissionsTest {

    /** In-memory [SafGrantStore] for JVM tests (no ContentResolver). */
    private class FakeGrantStore : SafGrantStore {
        val grants = LinkedHashMap<String, PersistedGrant>()
        val refuseUris = HashSet<String>()
        val refuseWriteUris = HashSet<String>()
        val takeCalls = ArrayList<Pair<String, Int>>()
        val releaseCalls = ArrayList<Pair<String, Int>>()

        override fun take(uri: String, flags: Int): Boolean {
            takeCalls.add(uri to flags)
            if (uri in refuseUris) return false
            if (flags and SafPermissions.FLAG_WRITE != 0 && uri in refuseWriteUris) return false
            val existing = grants[uri]
            val read = existing?.read == true || flags and SafPermissions.FLAG_READ != 0
            val write = existing?.write == true || flags and SafPermissions.FLAG_WRITE != 0
            grants[uri] = PersistedGrant(uri, read, write)
            return true
        }

        override fun release(uri: String, flags: Int): Boolean {
            releaseCalls.add(uri to flags)
            val existing = grants[uri] ?: return false
            var read = existing.read
            var write = existing.write
            if (flags and SafPermissions.FLAG_READ != 0) read = false
            if (flags and SafPermissions.FLAG_WRITE != 0) write = false
            if (!read && !write) {
                grants.remove(uri)
            } else {
                grants[uri] = existing.copy(read = read, write = write)
            }
            return true
        }

        override fun grants(): List<PersistedGrant> = grants.values.toList()
    }

    private val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic"
    private val documentUri = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fsong.mp3"

    @Test
    fun `tree_grant_requests_read_write_and_falls_back_to_read_only`() {
        val store = FakeGrantStore()
        val permissions = SafPermissions(store)

        assertTrue(permissions.persistTreePermission(treeUri, requestWrite = true))
        assertEquals(listOf(treeUri to (SafPermissions.FLAG_READ or SafPermissions.FLAG_WRITE)), store.takeCalls)
        assertTrue(permissions.hasPersisted(treeUri))
        assertTrue(permissions.hasPersistedWrite(treeUri))

        val readOnlyTree = "content://com.android.externalstorage.documents/tree/primary%3APhotos"
        store.refuseWriteUris.add(readOnlyTree)
        assertTrue(permissions.persistTreePermission(readOnlyTree, requestWrite = true))
        assertTrue(permissions.hasPersisted(readOnlyTree))
        assertFalse(permissions.hasPersistedWrite(readOnlyTree))
        // First call asked for READ|WRITE, fallback asked for READ only.
        val callsForTree = store.takeCalls.filter { it.first == readOnlyTree }.map { it.second }
        assertEquals(listOf(SafPermissions.FLAG_READ or SafPermissions.FLAG_WRITE, SafPermissions.FLAG_READ), callsForTree)
    }

    @Test
    fun `document_grant_is_persisted_and_released_independently_of_trees`() {
        val store = FakeGrantStore()
        val permissions = SafPermissions(store)
        assertTrue(permissions.persistTreePermission(treeUri, requestWrite = false))
        assertTrue(permissions.persistDocumentPermission(documentUri))
        assertEquals(listOf(treeUri), permissions.persistedRoots())
        assertEquals(listOf(documentUri), permissions.persistedDocuments())
        assertTrue(permissions.hasPersisted(documentUri))
        // Single documents only get read access.
        assertFalse(permissions.hasPersistedWrite(documentUri))

        permissions.releaseDocumentPermission(documentUri)
        assertFalse(permissions.hasPersisted(documentUri))
        assertTrue(permissions.persistedDocuments().isEmpty())
        assertTrue(permissions.hasPersisted(treeUri))

        permissions.releasePersistable(treeUri)
        assertFalse(permissions.hasPersisted(treeUri))
        assertTrue(permissions.persistedRoots().isEmpty())
    }

    @Test
    fun `refused_document_grant_returns_false_and_stores_nothing`() {
        val store = FakeGrantStore()
        val permissions = SafPermissions(store)
        val refused = "content://com.android.externalstorage.documents/document/primary%3AMusic%2Fdenied.mp3"
        store.refuseUris.add(refused)

        assertFalse(permissions.persistDocumentPermission(refused))
        assertFalse(permissions.hasPersisted(refused))
        assertTrue(permissions.persistedDocuments().isEmpty())
        assertEquals(listOf(refused to SafPermissions.FLAG_READ), store.takeCalls)
    }
}
