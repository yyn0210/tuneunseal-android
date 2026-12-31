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
 * value stored in `Track.path` and hashed into the track ID. Root tree URIs
 * accepted from `ACTION_OPEN_DOCUMENT_TREE` are normalized to their root
 * document URI for queries while callers keep the original tree URI string as
 * the stored root.
 *
 * SAF has no generic parent lookup, so [parentOf] uses a map populated by
 * [listChildren]/[findChild] plus a bounded breadth-first search over the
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
    private val lock = Any()

    /** Register a persisted tree root for parent lookups (thread-safe). */
    fun registerTreeRoot(treeUri: String) {
        synchronized(lock) {
            treeRoots.add(treeUri)
            parents.remove(treeUri)
        }
    }

    /** Forget a removed tree root. */
    fun unregisterTreeRoot(treeUri: String) {
        synchronized(lock) {
            treeRoots.remove(treeUri)
        }
    }

    private fun normalize(uri: String): String {
        val parsed = Uri.parse(uri)
        return try {
            if (DocumentsContract.isTreeUri(parsed)) {
                val segments = parsed.pathSegments
                val hasDocumentSegment = segments.contains("document")
                if (hasDocumentSegment) {
                    parsed.toString()
                } else {
                    val treeId = DocumentsContract.getTreeDocumentId(parsed)
                    DocumentsContract.buildDocumentUriUsingTree(parsed, treeId).toString()
                }
            } else {
                parsed.toString()
            }
        } catch (_: Exception) {
            uri
        }
    }

    private fun queryDoc(uri: String): DocInfo? {
        val target = Uri.parse(normalize(uri))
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
                        parents[childUri] = dirUri
                        parents[entry.uri] = dirUri
                        // Also map the normalized directory URI key.
                        parents.putIfAbsent(childUri, normalizedDir)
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
        return try {
            DocumentsContract.createDocument(resolver, parent, mimeType, displayName)?.toString()
        } catch (e: Exception) {
            throw DocumentIoException("创建文档失败：${e.message ?: "未知错误"}", e)
        }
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
        val target = Uri.parse(normalize(uri))
        return try {
            DocumentsContract.renameDocument(resolver, target, newDisplayName)?.toString()
        } catch (_: Exception) {
            null
        }
    }

    override fun delete(uri: String): Boolean {
        val target = Uri.parse(normalize(uri))
        return try {
            DocumentsContract.deleteDocument(resolver, target)
        } catch (_: Exception) {
            false
        }
    }

    override fun parentOf(uri: String): String? {
        synchronized(lock) {
            parents[uri]?.let { return it }
            parents[normalize(uri)]?.let { return it }
        }
        // Bounded BFS over registered tree roots (hidden dirs included because
        // a user may tag a file in a visible parent; depth/node capped).
        val rootsSnapshot = synchronized(lock) { treeRoots.toList() }
        for (root in rootsSnapshot) {
            val found = searchParent(root, uri)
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
                if (child.uri == targetUri) return node.uri
                if (child.isDirectory && node.depth < maxSearchDepth) {
                    queue.addLast(Node(child.uri, node.depth + 1))
                }
            }
        }
        return null
    }
}
