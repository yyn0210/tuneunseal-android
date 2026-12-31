package com.janeluo.tuneunseal.library

/**
 * A document or directory entry returned by [DocumentIo.listChildren].
 *
 * [uri] is the canonical identity used as `Track.path` and hashed into the
 * stable track ID (`trackIdForPath`).
 */
data class DocEntry(
    val uri: String,
    val name: String,
    val isDirectory: Boolean,
    val mimeType: String? = null,
)

/** Storage failure from [DocumentIo] (wraps SAF/ContentResolver errors). */
class DocumentIoException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Minimal document-storage abstraction used by the library engine and M3U
 * service. Production code uses the SAF implementation
 * (`AndroidSafDocumentIo`); JVM unit tests use an in-memory fake, which keeps
 * all scanning/import/tag-write rules testable without Android.
 *
 * All methods identify documents by URI string. Methods that fail to reach or
 * read a document throw [DocumentIoException]; `null`/`false` returns indicate
 * a normal negative result (not found / provider refused an operation).
 */
interface DocumentIo {
    /** Whether [uri] currently resolves to a readable document or tree. */
    fun exists(uri: String): Boolean

    /** Whether [uri] is a directory document. */
    fun isDirectory(uri: String): Boolean

    /** Direct children of directory [dirUri]; throws [DocumentIoException] on failure. */
    fun listChildren(dirUri: String): List<DocEntry>

    /** Direct child of [dirUri] with exact display name, or null. */
    fun findChild(dirUri: String, name: String): DocEntry?

    /** Display name of [uri] (document name without directories); throws if missing. */
    fun displayName(uri: String): String

    /**
     * Size in bytes of document [uri] when the provider reports it; `null`
     * when the size is unknown/unavailable or the document does not exist.
     * Must never throw.
     */
    fun sizeBytes(uri: String): Long? = null

    /**
     * Read a document's full bytes. Implementations must fail with
     * [DocumentIoException] when the document exceeds [maxBytes] so callers
     * never allocate unbounded memory.
     */
    fun readBytes(uri: String, maxBytes: Int = MAX_TAG_FILE_BYTES): ByteArray

    /** Create a new document in [parentUri]; returns its URI or null on refusal. */
    fun createDocument(parentUri: String, displayName: String, mimeType: String): String?

    /** Overwrite/truncate a document; throws [DocumentIoException] on failure. */
    fun writeBytes(uri: String, bytes: ByteArray)

    /** Rename a document within its parent; returns the resulting URI or null. */
    fun rename(uri: String, newDisplayName: String): String?

    /** Delete a document; returns whether it was removed. */
    fun delete(uri: String): Boolean

    /** Parent directory URI of [uri] when known/authorized; null otherwise. */
    fun parentOf(uri: String): String?

    /**
     * Canonical identity for [uri] used as `Track.path`, for track IDs,
     * dedupe and parent/root matching. SAF providers expose the same document
     * both as a plain `document/<docId>` URI (`ACTION_OPEN_DOCUMENT`) and as a
     * tree-scoped `tree/<treeId>/document/<docId>` URI (tree scan); SAF
     * implementations map both forms to the tree-scoped form when the document
     * lies under a registered tree. Must be idempotent and return [uri]
     * unchanged when the form cannot be resolved. Non-SAF implementations
     * keep [uri] as-is.
     */
    fun canonicalUri(uri: String): String = uri

    /** Register a tree root for canonicalization/query normalization. */
    fun registerTreeRoot(treeUri: String) {}

    /** Forget a removed tree root. */
    fun unregisterTreeRoot(treeUri: String) {}
}
