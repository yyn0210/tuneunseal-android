package com.janeluo.tuneunseal.library

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Android SAF implementation of [DocumentIo] over [ContentResolver] and
 * [DocumentsContract].
 *
 * Document URIs returned by [listChildren] are tree-scoped document URIs
 * (`content://<authority>/tree/<treeId>/document/<docId>`), which is also the
 * canonical value stored in `Track.path` and hashed into the track ID.
 * Plain `content://<authority>/document/<docId>` URIs returned by
 * `ACTION_OPEN_DOCUMENT` are canonicalized by [canonicalUri] to the
 * tree-scoped form whenever the document lies under a registered tree
 * (matched by authority/document id, including a bounded tree walk for
 * providers whose document ids are not path-like), so tree scans and
 * single-file imports of the same physical document share one identity,
 * parent lookup and dedupe key. Documents outside every registered tree keep
 * their plain document URI and have no writable parent.
 *
 * Root tree URIs accepted from `ACTION_OPEN_DOCUMENT_TREE` are normalized to
 * their root document URI for queries while callers keep the original tree URI
 * string as the stored root.
 *
 * SAF has no generic parent lookup, so [parentOf] uses a map populated by
 * [listChildren]/[findChild], a direct doc-id path derivation for path-like
 * provider document ids, and a bounded breadth-first search over the
 * registered tree roots. A document outside every registered tree has no
 * writable parent, so tag editing is rejected for it (see
 * `docs/parity-differences.md`).
 */
class AndroidSafDocumentIo(
    private val resolver: ContentResolver,
    private val maxSearchDepth: Int = 64,
    private val maxSearchNodes: Int = 50_000,
) : DocumentIo {

    private data class DocInfo(
        val docId: String,
        val name: String,
        val mimeType: String?,
        val isDirectory: Boolean,
    )

    private val parents = HashMap<String, String>()
    private val treeRoots = LinkedHashSet<String>()
    // "authority|docId" -> canonical tree-scoped document URI observed from
    // provider enumeration/query; lets non-path-like document ids resolve too.
    private val knownTreeDocs = HashMap<String, String>()
    private val unresolvedDocKeys = HashSet<String>()
    private val lock = Any()

    /** Register a persisted tree root for parent lookups (thread-safe). */
    override fun registerTreeRoot(treeUri: String) {
        synchronized(lock) {
            treeRoots.add(treeUri)
            parents.remove(treeUri)
            unresolvedDocKeys.clear()
        }
    }

    /** Forget a removed tree root and mappings derived from it. */
    override fun unregisterTreeRoot(treeUri: String) {
        synchronized(lock) {
            treeRoots.remove(treeUri)
            parents.entries.removeAll { (key, value) ->
                inTreeOf(treeUri, key) || inTreeOf(treeUri, value)
            }
            knownTreeDocs.entries.removeAll { entry -> inTreeOf(treeUri, entry.value) }
            unresolvedDocKeys.clear()
        }
    }

    /**
     * Canonical form: tree roots stay tree roots, tree-scoped documents stay
     * tree-scoped, and plain document URIs under a registered tree are mapped
     * to that tree's document URI. Everything else is returned unchanged.
     */
    override fun canonicalUri(uri: String): String {
        val parsed = SafUriIdentity.parse(uri)
        if (parsed !is SafUriIdentity.Document) return uri
        val rootsSnapshot: List<String>
        val knownSnapshot: Map<String, String>
        synchronized(lock) {
            rootsSnapshot = treeRoots.toList()
            knownSnapshot = HashMap(knownTreeDocs)
        }
        val quick = SafUriIdentity.canonicalUri(uri, rootsSnapshot, knownSnapshot)
        if (quick != uri) {
            val quickParsed = SafUriIdentity.parse(quick)
            if (quickParsed is SafUriIdentity.TreeDocument) {
                return treeScopedDocumentUri(quickParsed.authority, quickParsed.treeId, quickParsed.docId)
            }
            return quick
        }
        val key = "${parsed.authority}|${parsed.docId}"
        synchronized(lock) {
            if (key in unresolvedDocKeys) return uri
        }
        val found = locateDocumentInTrees(parsed.authority, parsed.docId, rootsSnapshot)
        if (found != null) return found
        synchronized(lock) { unresolvedDocKeys.add(key) }
        return uri
    }

    private fun locateDocumentInTrees(authority: String, docId: String, roots: List<String>): String? {
        if (roots.isEmpty()) return null
        data class Node(val uri: String, val depth: Int)
        val queue = ArrayDeque<Node>()
        val seen = HashSet<String>()
        for (root in roots) {
            val parsedRoot = SafUriIdentity.parse(root) as? SafUriIdentity.TreeRoot ?: continue
            if (parsedRoot.authority != authority) continue
            queue.addLast(Node(root, 0))
        }
        var visited = 0
        while (queue.isNotEmpty() && visited < maxSearchNodes) {
            val node = queue.removeFirst()
            if (!seen.add(node.uri)) continue
            visited += 1
            if (node.depth > maxSearchDepth) continue
            val children = try {
                listChildren(node.uri)
            } catch (_: Exception) {
                continue
            }
            for (child in children) {
                val childParsed = SafUriIdentity.parse(child.uri)
                if (childParsed is SafUriIdentity.TreeDocument &&
                    childParsed.authority == authority &&
                    childParsed.docId == docId
                ) {
                    return child.uri
                }
                if (child.isDirectory && node.depth < maxSearchDepth) {
                    queue.addLast(Node(child.uri, node.depth + 1))
                }
            }
        }
        return null
    }

    private fun treeScopedDocumentUri(authority: String, treeId: String, docId: String): String {
        return try {
            val treeUri = Uri.parse(SafUriIdentity.buildTreeRootUri(authority, treeId))
            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString()
        } catch (_: Exception) {
            SafUriIdentity.buildTreeDocumentUri(authority, treeId, docId)
        }
    }

    private fun inTreeOf(rootUri: String, candidate: String): Boolean {
        if (candidate == rootUri) return true
        if (candidate.startsWith(rootUri.trimEnd('/') + "/")) return true
        val rootParsed = SafUriIdentity.parse(rootUri) as? SafUriIdentity.TreeRoot ?: return false
        val candidateParsed = SafUriIdentity.parse(candidate)
        return candidateParsed is SafUriIdentity.TreeDocument &&
            candidateParsed.authority == rootParsed.authority &&
            candidateParsed.treeId == rootParsed.treeId
    }

    private fun normalize(uri: String): String {
        val canonical = canonicalUri(uri)
        val parsed = SafUriIdentity.parse(canonical)
        return if (parsed is SafUriIdentity.TreeRoot) {
            try {
                val treeUri = Uri.parse(canonical)
                val treeId = DocumentsContract.getTreeDocumentId(treeUri)
                DocumentsContract.buildDocumentUriUsingTree(treeUri, treeId).toString()
            } catch (_: Exception) {
                canonical
            }
        } else {
            canonical
        }
    }

    private fun queryDoc(uri: String): DocInfo? {
        val targetString = normalize(uri)
        val target = Uri.parse(targetString)
        val parsed = SafUriIdentity.parse(targetString)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        try {
            resolver.query(target, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val docId = cursor.getString(0) ?: return null
                val name = cursor.getString(1) ?: docId.substringAfterLast('/')
                val mime = cursor.getString(2)
                if (parsed is SafUriIdentity.TreeDocument && target.authority != null) {
                    synchronized(lock) {
                        knownTreeDocs["${parsed.authority}|$docId"] = targetString
                    }
                }
                return DocInfo(
                    docId = docId,
                    name = name,
                    mimeType = mime,
                    isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                )
            }
        } catch (_: Exception) {
            return null
        }
        return null
    }

    override fun exists(uri: String): Boolean = queryDoc(uri) != null

    override fun isDirectory(uri: String): Boolean = queryDoc(uri)?.isDirectory ?: false

    /**
     * Query `OpenableColumns.SIZE` / `DocumentsContract.Document.COLUMN_SIZE`
     * for the document, falling back to the asset file descriptor length when
     * the provider does not report a column value. Never throws.
     */
    override fun sizeBytes(uri: String): Long? {
        val target = try {
            Uri.parse(normalize(uri))
        } catch (_: Exception) {
            return null
        }
        val columns = listOf(
            DocumentsContract.Document.COLUMN_SIZE,
            android.provider.OpenableColumns.SIZE,
        )
        for (column in columns) {
            try {
                resolver.query(target, arrayOf(column), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIndex = cursor.getColumnIndex(column)
                        if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                            val size = cursor.getLong(sizeIndex)
                            if (size >= 0L) return size
                        }
                    }
                }
            } catch (_: Exception) {
                // Provider may reject this projection; try the next column.
            }
        }
        return try {
            resolver.openAssetFileDescriptor(target, "r")?.use { afd ->
                if (afd.length >= 0L) afd.length else null
            }
        } catch (_: Exception) {
            null
        }
    }

    override fun listChildren(dirUri: String): List<DocEntry> {
        val normalizedDir = normalize(dirUri)
        val dir = Uri.parse(normalizedDir)
        val docId = try {
            DocumentsContract.getDocumentId(dir)
        } catch (e: Exception) {
            throw DocumentIoException("无法读取目录标识：$dirUri", e)
        }
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(dir, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val result = ArrayList<DocEntry>()
        val authority = dir.authority
        try {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val childDocId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: ""
                    val mime = cursor.getString(2)
                    val childUri = DocumentsContract.buildDocumentUriUsingTree(dir, childDocId).toString()
                    val entry = DocEntry(
                        uri = childUri,
                        name = name,
                        isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR,
                        mimeType = mime,
                    )
                    result.add(entry)
                    synchronized(lock) {
                        parents[childUri] = normalizedDir
                        if (authority != null) {
                            knownTreeDocs["$authority|$childDocId"] = childUri
                        }
                    }
                }
            } ?: throw DocumentIoException("无法读取目录：$dirUri")
        } catch (e: DocumentIoException) {
            throw e
        } catch (e: Exception) {
            throw DocumentIoException("读取目录失败：${e.message ?: "未知错误"}", e)
        }
        return result
    }

    override fun findChild(dirUri: String, name: String): DocEntry? {
        val children = try {
            listChildren(dirUri)
        } catch (_: Exception) {
            return null
        }
        return children.firstOrNull { it.name == name }
    }

    override fun displayName(uri: String): String {
        val info = queryDoc(uri) ?: throw DocumentIoException("无法读取文档名称：$uri")
        return info.name
    }

    override fun readBytes(uri: String, maxBytes: Int): ByteArray {
        val target = Uri.parse(normalize(uri))
        val input = try {
            resolver.openInputStream(target)
        } catch (e: Exception) {
            throw DocumentIoException("无法打开文档：${e.message ?: "未知错误"}", e)
        } ?: throw DocumentIoException("无法打开文档：$uri")
        try {
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) {
                        throw DocumentIoException("音频文件过大（上限 ${maxBytes / (1024 * 1024)} MiB）")
                    }
                    out.write(buffer, 0, read)
                }
                return out.toByteArray()
            }
        } catch (e: DocumentIoException) {
            throw e
        } catch (e: IOException) {
            throw DocumentIoException("读取文档失败：${e.message ?: "未知错误"}", e)
        }
    }

    override fun createDocument(parentUri: String, displayName: String, mimeType: String): String? {
        val parent = Uri.parse(normalize(parentUri))
        val created = try {
            DocumentsContract.createDocument(resolver, parent, mimeType, displayName)?.toString()
        } catch (e: Exception) {
            throw DocumentIoException("创建文档失败：${e.message ?: "未知错误"}", e)
        } ?: return null
        val canonical = scopedToParent(parentUri, created)
        val parsed = SafUriIdentity.parse(canonical)
        if (parsed is SafUriIdentity.TreeDocument) {
            synchronized(lock) {
                knownTreeDocs["${parsed.authority}|${parsed.docId}"] = canonical
            }
        }
        return canonical
    }

    override fun writeBytes(uri: String, bytes: ByteArray) {
        val target = Uri.parse(normalize(uri))
        val output = try {
            try {
                resolver.openOutputStream(target, "wt")
            } catch (_: FileNotFoundException) {
                resolver.openOutputStream(target, "w")
            }
        } catch (e: Exception) {
            throw DocumentIoException("无法打开文档写入：${e.message ?: "未知错误"}", e)
        } ?: throw DocumentIoException("无法打开文档写入：$uri")
        try {
            output.use { stream ->
                stream.write(bytes)
                stream.flush()
            }
        } catch (e: IOException) {
            throw DocumentIoException("写入文档失败：${e.message ?: "未知错误"}", e)
        }
    }

    override fun rename(uri: String, newDisplayName: String): String? {
        val normalized = normalize(uri)
        val target = Uri.parse(normalized)
        return try {
            val renamedRaw = DocumentsContract.renameDocument(resolver, target, newDisplayName)?.toString()
                ?: return null
            val renamed = scopedToParent(normalized, renamedRaw)
            updateAfterRename(normalized, renamed)
            renamed
        } catch (_: Exception) {
            null
        }
    }

    /** Keep a URI returned by a provider inside [parentUri]'s tree scope. */
    private fun scopedToParent(parentUri: String, childRaw: String): String {
        val parentParsed = SafUriIdentity.parse(normalize(parentUri)) as? SafUriIdentity.TreeDocument
            ?: return canonicalUri(childRaw)
        val childParsed = SafUriIdentity.parse(childRaw)
        return when (childParsed) {
            is SafUriIdentity.Document -> {
                if (childParsed.authority == parentParsed.authority) {
                    treeScopedDocumentUri(parentParsed.authority, parentParsed.treeId, childParsed.docId)
                } else {
                    childRaw
                }
            }
            is SafUriIdentity.TreeDocument -> childRaw
            else -> childRaw
        }
    }

    private fun updateAfterRename(oldNormalized: String, newUri: String) {
        val newCanonical = normalize(newUri)
        val oldParsed = SafUriIdentity.parse(oldNormalized)
        val newParsed = SafUriIdentity.parse(newCanonical)
        val oldDocId = SafUriIdentity.docId(oldNormalized)
        val newDocId = SafUriIdentity.docId(newCanonical)
        val authority = SafUriIdentity.authority(newCanonical) ?: SafUriIdentity.authority(oldNormalized)
        synchronized(lock) {
            val parent = parents.remove(oldNormalized)
            if (parent != null) parents[newCanonical] = parent
            if (authority != null && oldDocId != null) {
                knownTreeDocs.remove("$authority|$oldDocId")
            }
            if (authority != null && newDocId != null && newParsed is SafUriIdentity.TreeDocument) {
                knownTreeDocs["$authority|$newDocId"] = newCanonical
            }
            if (oldParsed is SafUriIdentity.TreeDocument && newParsed !is SafUriIdentity.TreeDocument) {
                unresolvedDocKeys.clear()
            }
        }
    }

    override fun delete(uri: String): Boolean {
        val normalized = normalize(uri)
        val target = Uri.parse(normalized)
        val deleted = try {
            DocumentsContract.deleteDocument(resolver, target)
        } catch (_: Exception) {
            false
        }
        if (deleted) {
            val docId = SafUriIdentity.docId(normalized)
            val authority = SafUriIdentity.authority(normalized)
            synchronized(lock) {
                parents.remove(normalized)
                if (authority != null && docId != null) {
                    knownTreeDocs.remove("$authority|$docId")
                }
            }
        }
        return deleted
    }

    override fun parentOf(uri: String): String? {
        val canonical = canonicalUri(uri)
        synchronized(lock) {
            parents[canonical]?.let { return it }
            parents[uri]?.let { return it }
        }
        val normalized = normalize(canonical)
        synchronized(lock) {
            parents[normalized]?.let { return it }
        }
        val parsed = SafUriIdentity.parse(canonical)
        if (parsed is SafUriIdentity.TreeDocument) {
            val slash = parsed.docId.lastIndexOf('/')
            if (slash > 0) {
                val parentDocId = parsed.docId.substring(0, slash)
                if (parentDocId == parsed.treeId || parentDocId.startsWith("${parsed.treeId}/")) {
                    val parentUri = treeScopedDocumentUri(parsed.authority, parsed.treeId, parentDocId)
                    if (queryDoc(parentUri)?.isDirectory == true) return parentUri
                }
            }
        }
        // Bounded BFS over registered tree roots (hidden dirs included because
        // a user may tag a file in a visible parent; depth/node capped).
        val rootsSnapshot = synchronized(lock) { treeRoots.toList() }
        for (root in rootsSnapshot) {
            val found = searchParent(root, canonical)
            if (found != null) return found
        }
        return null
    }

    private fun searchParent(rootUri: String, targetUri: String): String? {
        data class Node(val uri: String, val depth: Int)
        val queue = ArrayDeque<Node>()
        queue.addLast(Node(rootUri, 0))
        var visited = 0
        val seen = HashSet<String>()
        val targetIdentity = SafUriIdentity.documentIdentity(targetUri)
        while (queue.isNotEmpty() && visited < maxSearchNodes) {
            val node = queue.removeFirst()
            if (!seen.add(node.uri)) continue
            visited += 1
            if (node.depth > maxSearchDepth) continue
            val children = try {
                listChildren(node.uri)
            } catch (_: Exception) {
                continue
            }
            for (child in children) {
                val matches = child.uri == targetUri ||
                    (targetIdentity != null &&
                        SafUriIdentity.documentIdentity(child.uri) == targetIdentity)
                if (matches) return normalize(node.uri)
                if (child.isDirectory && node.depth < maxSearchDepth) {
                    queue.addLast(Node(child.uri, node.depth + 1))
                }
            }
        }
        return null
    }
}
