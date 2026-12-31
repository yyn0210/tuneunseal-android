package com.janeluo.tuneunseal.library

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri

/**
 * Persistent SAF URI permission operations, kept behind an interface so
 * permission persistence/release paths can be exercised by JVM tests without
 * a real `ContentResolver`.
 */
interface UriPermissionController {
    /** Persist read+write (falling back to read) access to a tree URI. */
    fun persistTreePermission(treeUri: String, requestWrite: Boolean = true): Boolean

    /** Persist read access to one document URI selected via `ACTION_OPEN_DOCUMENT`. */
    fun persistDocumentPermission(documentUri: String): Boolean

    /** Release persisted read/write permissions for a tree URI (best effort). */
    fun releasePersistable(treeUri: String)

    /** Release persisted read permission for one document URI (best effort). */
    fun releaseDocumentPermission(documentUri: String)

    /** True when read access to [uri] is currently persisted. */
    fun hasPersisted(uri: String): Boolean

    /** True when read+write access to [uri] is currently persisted. */
    fun hasPersistedWrite(uri: String): Boolean

    /** All persisted tree-root URIs currently held by this app. */
    fun persistedRoots(): List<String>

    /** All persisted single-document URIs currently held by this app. */
    fun persistedDocuments(): List<String>
}

/** One persisted URI grant, independent of Android `UriPermission`. */
data class PersistedGrant(
    val uri: String,
    val read: Boolean,
    val write: Boolean,
)

/**
 * Raw platform permission operations. The production implementation wraps
 * `ContentResolver.takePersistableUriPermission` /
 * `releasePersistableUriPermission` / `persistedUriPermissions`; JVM tests
 * inject an in-memory implementation.
 *
 * Flags use [SafPermissions.FLAG_READ] / [SafPermissions.FLAG_WRITE].
 */
interface SafGrantStore {
    /** Persist the requested access; false when the provider refuses it. */
    fun take(uri: String, flags: Int): Boolean

    /** Release the requested access (best effort). Returns true on success. */
    fun release(uri: String, flags: Int): Boolean

    /** All grants currently persisted by this app. */
    fun grants(): List<PersistedGrant>
}

/**
 * Persistent SAF tree/document URI permission helper.
 *
 * `ACTION_OPEN_DOCUMENT_TREE` and `ACTION_OPEN_DOCUMENT` grants are
 * session-scoped until persisted: the UI/manager must call
 * [persistTreePermission] / [persistDocumentPermission] before the grant is
 * lost so rescans, single-file imports and tag writeback keep working across
 * process restarts. Only [persistedRoots] are rescanned/edited as trees;
 * single-file documents persist read access and are released when removed.
 */
class SafPermissions(private val store: SafGrantStore) : UriPermissionController {

    constructor(resolver: ContentResolver) : this(ContentResolverGrantStore(resolver))

    /**
     * Persist read+write access to [treeUri]. Falls back to read-only when the
     * provider/intent granted only read. Returns true when at least read access
     * is persisted.
     */
    override fun persistTreePermission(treeUri: String, requestWrite: Boolean): Boolean {
        if (requestWrite && store.take(treeUri, FLAG_READ or FLAG_WRITE)) return true
        return store.take(treeUri, FLAG_READ)
    }

    /**
     * Persist read access to one document selected with `ACTION_OPEN_DOCUMENT`.
     * Returns false when the provider refuses the persistent grant.
     */
    override fun persistDocumentPermission(documentUri: String): Boolean =
        store.take(documentUri, FLAG_READ)

    /** Release persisted read/write permissions for [treeUri] (best effort). */
    override fun releasePersistable(treeUri: String) {
        if (store.release(treeUri, FLAG_READ or FLAG_WRITE)) return
        store.release(treeUri, FLAG_READ)
    }

    /** Release persisted read permission for one document URI (best effort). */
    override fun releaseDocumentPermission(documentUri: String) {
        store.release(documentUri, FLAG_READ)
    }

    /** True when read access to [uri] is currently persisted. */
    override fun hasPersisted(uri: String): Boolean =
        store.grants().any { it.uri == uri && it.read }

    /** True when read+write access to [uri] is currently persisted. */
    override fun hasPersistedWrite(uri: String): Boolean =
        store.grants().any { it.uri == uri && it.read && it.write }

    /** All persisted tree-root URIs currently held by this app. */
    override fun persistedRoots(): List<String> =
        store.grants().map { it.uri }.filter { SafUriIdentity.isTreeRoot(it) }

    /** All persisted single-document URIs currently held by this app. */
    override fun persistedDocuments(): List<String> =
        store.grants().map { it.uri }.filterNot { SafUriIdentity.isTreeRoot(it) }

    companion object {
        // Numeric values match android.content.Intent.FLAG_GRANT_*_URI_PERMISSION
        // so this file's permission logic stays JVM-testable without Android stubs.
        const val FLAG_READ: Int = 1
        const val FLAG_WRITE: Int = 2
    }
}

/** Production [SafGrantStore] backed by [ContentResolver]. */
private class ContentResolverGrantStore(
    private val resolver: ContentResolver,
) : SafGrantStore {

    override fun take(uri: String, flags: Int): Boolean = try {
        resolver.takePersistableUriPermission(Uri.parse(uri), toIntentFlags(flags))
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    override fun release(uri: String, flags: Int): Boolean = try {
        resolver.releasePersistableUriPermission(Uri.parse(uri), toIntentFlags(flags))
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    override fun grants(): List<PersistedGrant> =
        resolver.persistedUriPermissions.map { permission ->
            PersistedGrant(
                uri = permission.uri.toString(),
                read = permission.isReadPermission,
                write = permission.isWritePermission,
            )
        }

    private fun toIntentFlags(flags: Int): Int {
        var result = 0
        if (flags and SafPermissions.FLAG_READ != 0) {
            result = result or Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        if (flags and SafPermissions.FLAG_WRITE != 0) {
            result = result or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        }
        return result
    }
}
