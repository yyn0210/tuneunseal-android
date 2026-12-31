package com.janeluo.tuneunseal.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafUriIdentityTest {

    private val authority = "com.android.externalstorage.documents"

    @Test
    fun `parses_percent_encoded_plain_tree_root_and_tree_document_uris`() {
        val plain = SafUriIdentity.buildDocumentUri(authority, "primary:Music/中文.mp3")
        assertEquals(
            "content://$authority/document/primary%3AMusic%2F%E4%B8%AD%E6%96%87.mp3",
            plain,
        )
        val parsedPlain = SafUriIdentity.parse(plain) as SafUriIdentity.Document
        assertEquals(authority, parsedPlain.authority)
        assertEquals("primary:Music/中文.mp3", parsedPlain.docId)

        val treeRoot = SafUriIdentity.buildTreeRootUri(authority, "primary:Music")
        val parsedRoot = SafUriIdentity.parse(treeRoot) as SafUriIdentity.TreeRoot
        assertEquals("primary:Music", parsedRoot.treeId)
        assertTrue(SafUriIdentity.isTreeRoot(treeRoot))
        assertFalse(SafUriIdentity.isTreeRoot(plain))

        val treeDoc = SafUriIdentity.buildTreeDocumentUri(authority, "primary:Music", "primary:Music/a.mp3")
        val parsedDoc = SafUriIdentity.parse(treeDoc) as SafUriIdentity.TreeDocument
        assertEquals("primary:Music", parsedDoc.treeId)
        assertEquals("primary:Music/a.mp3", parsedDoc.docId)
        assertEquals("$authority|primary:Music/a.mp3", SafUriIdentity.documentIdentity(treeDoc))
        val plainA = SafUriIdentity.buildDocumentUri(authority, "primary:Music/a.mp3")
        assertEquals("$authority|primary:Music/a.mp3", SafUriIdentity.documentIdentity(plainA))
        assertTrue(SafUriIdentity.parse("https://example.com/x") is SafUriIdentity.Other)
    }

    @Test
    fun `canonical_uri_maps_plain_document_under_registered_tree_and_is_idempotent`() {
        val root = SafUriIdentity.buildTreeRootUri(authority, "primary:Music")
        val nestedRoot = SafUriIdentity.buildTreeRootUri(authority, "primary:Music/sub")
        val plain = SafUriIdentity.buildDocumentUri(authority, "primary:Music/sub/a.mp3")
        val expected = SafUriIdentity.buildTreeDocumentUri(authority, "primary:Music/sub", "primary:Music/sub/a.mp3")

        // Longest matching tree wins.
        assertEquals(expected, SafUriIdentity.canonicalUri(plain, listOf(root, nestedRoot)))
        // Idempotent once tree-scoped.
        assertEquals(expected, SafUriIdentity.canonicalUri(expected, listOf(root, nestedRoot)))

        val outside = SafUriIdentity.buildDocumentUri(authority, "primary:Other/a.mp3")
        assertEquals(outside, SafUriIdentity.canonicalUri(outside, listOf(root)))

        // No registered root: unchanged.
        assertEquals(plain, SafUriIdentity.canonicalUri(plain, emptyList()))

        // Observed mapping works for non-path-like provider document ids too.
        val opaquePlain = SafUriIdentity.buildDocumentUri(authority, "opaque-42")
        val opaqueTree = SafUriIdentity.buildTreeDocumentUri(authority, "opaque-tree", "opaque-42")
        assertEquals(
            opaqueTree,
            SafUriIdentity.canonicalUri(
                opaquePlain,
                listOf(SafUriIdentity.buildTreeRootUri(authority, "opaque-tree")),
                mapOf("$authority|opaque-42" to opaqueTree),
            ),
        )
    }

    @Test
    fun `is_under_root_and_same_document_ignore_plain_vs_tree_uri_shape`() {
        val root = SafUriIdentity.buildTreeRootUri(authority, "primary:Music")
        val plain = SafUriIdentity.buildDocumentUri(authority, "primary:Music/album/song.mp3")
        val treeDoc = SafUriIdentity.buildTreeDocumentUri(authority, "primary:Music", "primary:Music/album/song.mp3")
        val otherTree = SafUriIdentity.buildTreeDocumentUri(authority, "primary:Other", "primary:Other/song.mp3")

        assertTrue(SafUriIdentity.isUnderRoot(plain, root))
        assertTrue(SafUriIdentity.isUnderRoot(treeDoc, root))
        assertTrue(SafUriIdentity.isUnderRoot(root, root))
        assertFalse(SafUriIdentity.isUnderRoot(otherTree, root))
        assertFalse(SafUriIdentity.isUnderRoot(SafUriIdentity.buildDocumentUri(authority, "primary:Other/song.mp3"), root))
        assertFalse(SafUriIdentity.isUnderRoot(plain, SafUriIdentity.buildTreeRootUri("other.authority", "primary:Music")))

        assertTrue(SafUriIdentity.sameDocument(plain, treeDoc))
        assertFalse(SafUriIdentity.sameDocument(plain, otherTree))
        assertFalse(SafUriIdentity.sameDocument("content://test/a", "content://test/b"))

        // Plain path-like URIs keep prefix behavior (FakeDocumentIo/tests).
        assertTrue(SafUriIdentity.isUnderRoot("content://test/library/a.mp3", "content://test/library"))
        assertFalse(SafUriIdentity.isUnderRoot("content://test/library2/a.mp3", "content://test/library"))
    }

    @Test
    fun `percent_encode_decode_round_trips_unicode_and_reserved_chars`() {
        val original = "primary:Music/专辑 (2024)/a%20b.mp3"
        val encoded = SafUriIdentity.percentEncode(original)
        assertEquals(original, SafUriIdentity.percentDecode(encoded))
        assertEquals(original.replace("%20", " "), SafUriIdentity.percentDecode(original))
        assertNotNull(SafUriIdentity.parse(SafUriIdentity.buildTreeDocumentUri(authority, original, original)))
    }
}
