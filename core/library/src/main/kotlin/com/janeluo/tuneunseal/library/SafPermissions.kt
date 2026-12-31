package com.janeluo.tuneunseal.library

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri

/**
 * Persistent SAF tree URI permission helper.
 *
 * `ACTION_OPEN_DOCUMENT_TREE` grants temporary read/write access; the UI must
 * call [persistTreePermission] before the grant is lost so rescans and tag
 * writeback keep working across process restarts. Only [persistedRoots] can be
 * rescanned/edited as trees.
 */
class SafPermissions(private val resolver: ContentResolver) {

    /**
     * Persist read+write access to [treeUri]. Falls back to read-only when the
     * provider/intent granted only read. Returns true when at least read access
     * is persisted.
     */
    fun persistTreePermission(treeUri: String, requestWrite: Boolean = true): Boolean {
        val uri = Uri.parse(treeUri)
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (requestWrite) {
            try {
                resolver.takePersistableUriPermission(uri, read or write)
                return true
            } catch (_: SecurityException) {
                // Fall through to read-only.
            }
        }
        return try {
            resolver.takePersistableUriPermission(uri, read)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    /** Release persisted read/write permissions for [treeUri] (best effort). */
    fun releasePersistable(treeUri: String) {
        val uri = Uri.parse(treeUri)
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            resolver.releasePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            try {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
        }
    }

    /** True when read access to [uri] is currently persisted. */
    fun hasPersisted(uri: String): Boolean =
        resolver.persistedUriPermissions.any { it.uri.toString() == uri && it.isReadPermission }

    /** True when read+write access to [uri] is currently persisted. */
    fun hasPersistedWrite(uri: String): Boolean =
        resolver.persistedUriPermissions.any {
            it.uri.toString() == uri && it.isReadPermission && it.isWritePermission
        }

    /** All persisted tree/document URIs currently held by this app. */
    fun persistedRoots(): List<String> =
        resolver.persistedUriPermissions.map { it.uri.toString() }
}
