package com.janeluo.tuneunseal.library

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin SAF URI parsing and identity helpers.
 *
 * SAF exposes the same document in two shapes:
 * - plain document URI returned by `ACTION_OPEN_DOCUMENT`:
 *   `content://<authority>/document/<docId>`
 * - tree-scoped document URI produced while walking an authorized tree:
 *   `content://<authority>/tree/<treeId>/document/<docId>`
 *
 * Document IDs are percent-encoded in the URI (for example
 * `primary%3AMusic%2Fsong.mp3` decodes to `primary:Music/song.mp3`). Keeping
 * this parsing free of `android.net.Uri`/`DocumentsContract` makes identity,
 * canonicalization and root matching deterministic and unit-testable on the
 * JVM; [AndroidSafDocumentIo] and [SafPermissions] use the same rules.
 */
internal object SafUriIdentity {

    sealed interface Parsed {
        val raw: String
    }

    data class TreeRoot(
        val authority: String,
        val treeId: String,
        override val raw: String,
    ) : Parsed

    data class TreeDocument(
        val authority: String,
        val treeId: String,
        val docId: String,
        override val raw: String,
    ) : Parsed

    data class Document(
        val authority: String,
        val docId: String,
        override val raw: String,
    ) : Parsed

    data class Other(override val raw: String) : Parsed

    fun parse(uri: String): Parsed {
        if (!uri.startsWith("content://")) return Other(uri)
        val withoutFragment = uri.substringBefore('#')
        val withoutQuery = withoutFragment.substringBefore('?')
        val rest = withoutQuery.removePrefix("content://")
        val slash = rest.indexOf('/')
        if (slash <= 0) return Other(uri)
        val authority = rest.substring(0, slash)
        val rawSegments = rest.substring(slash + 1).split('/').filter { it.isNotEmpty() }
        return when {
            rawSegments.size == 2 && rawSegments[0] == "tree" ->
                TreeRoot(authority, percentDecode(rawSegments[1]), uri)
            rawSegments.size == 4 && rawSegments[0] == "tree" && rawSegments[2] == "document" ->
                TreeDocument(
                    authority = authority,
                    treeId = percentDecode(rawSegments[1]),
                    docId = percentDecode(rawSegments[3]),
                    raw = uri,
                )
            rawSegments.size == 2 && rawSegments[0] == "document" ->
                Document(authority, percentDecode(rawSegments[1]), uri)
            else -> Other(uri)
        }
    }

    fun isTreeRoot(uri: String): Boolean = parse(uri) is TreeRoot

    fun documentIdentity(uri: String): String? = when (val parsed = parse(uri)) {
        is TreeDocument -> "${parsed.authority}|${parsed.docId}"
        is Document -> "${parsed.authority}|${parsed.docId}"
        else -> null
    }

    fun authority(uri: String): String? = when (val parsed = parse(uri)) {
        is TreeRoot -> parsed.authority
        is TreeDocument -> parsed.authority
        is Document -> parsed.authority
        else -> null
    }

    fun docId(uri: String): String? = when (val parsed = parse(uri)) {
        is TreeDocument -> parsed.docId
        is Document -> parsed.docId
        else -> null
    }

    fun treeId(uri: String): String? = when (val parsed = parse(uri)) {
        is TreeRoot -> parsed.treeId
        is TreeDocument -> parsed.treeId
        else -> null
    }

    fun buildTreeRootUri(authority: String, treeId: String): String =
        "content://$authority/tree/${percentEncode(treeId)}"

    fun buildTreeDocumentUri(authority: String, treeId: String, docId: String): String =
        "content://$authority/tree/${percentEncode(treeId)}/document/${percentEncode(docId)}"

    fun buildDocumentUri(authority: String, docId: String): String =
        "content://$authority/document/${percentEncode(docId)}"

    /** Whether [docId] is [treeId] itself or a path-like descendant of it. */
    fun matchesTree(docId: String, treeId: String): Boolean =
        docId == treeId || docId.startsWith("$treeId/")

    /**
     * Map a plain document URI to the tree-scoped document URI of a registered
     * tree when the authority matches and the document id is path-like under
     * the tree's document id (or a previously observed mapping is known).
     * Other URIs are returned unchanged. Idempotent.
     */
    fun canonicalUri(
        uri: String,
        treeRoots: Collection<String>,
        knownTreeDocs: Map<String, String> = emptyMap(),
    ): String {
        val parsed = parse(uri)
        if (parsed !is Document) return uri
        knownTreeDocs["${parsed.authority}|${parsed.docId}"]?.let { return it }
        val match = treeRoots.asSequence()
            .mapNotNull { parse(it) as? TreeRoot }
            .filter { it.authority == parsed.authority && matchesTree(parsed.docId, it.treeId) }
            .maxByOrNull { it.treeId.length }
            ?: return uri
        return buildTreeDocumentUri(parsed.authority, match.treeId, parsed.docId)
    }

    /**
     * Whether [path] denotes [rootUri] itself or a document below it. Works
     * for both raw path-like URIs and SAF tree/plain-document URI pairs.
     */
    fun isUnderRoot(path: String, rootUri: String): Boolean {
        if (path == rootUri) return true
        if (path.startsWith(rootUri.trimEnd('/') + "/")) return true
        val pathParsed = parse(path)
        return when (val rootParsed = parse(rootUri)) {
            is TreeRoot -> when (pathParsed) {
                is TreeDocument ->
                    pathParsed.authority == rootParsed.authority && pathParsed.treeId == rootParsed.treeId
                is Document ->
                    pathParsed.authority == rootParsed.authority &&
                        matchesTree(pathParsed.docId, rootParsed.treeId)
                else -> false
            }
            is Document -> when (pathParsed) {
                is TreeDocument ->
                    pathParsed.authority == rootParsed.authority &&
                        matchesTree(pathParsed.docId, rootParsed.docId)
                is Document ->
                    pathParsed.authority == rootParsed.authority &&
                        matchesTree(pathParsed.docId, rootParsed.docId)
                else -> false
            }
            else -> false
        }
    }

    fun sameDocument(first: String, second: String): Boolean {
        if (first == second) return true
        val firstIdentity = documentIdentity(first)
        val secondIdentity = documentIdentity(second)
        return firstIdentity != null && firstIdentity == secondIdentity
    }

    fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hi = hexDigit(value[i + 1])
                val lo = hexDigit(value[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            i += 1
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    fun percentEncode(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(StandardCharsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val unreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
            if (unreserved) {
                out.append(c.toChar())
            } else {
                out.append('%')
                out.append(HEX[c ushr 4])
                out.append(HEX[c and 0x0F])
            }
        }
        return out.toString()
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }

    private val HEX = "0123456789ABCDEF".toCharArray()
}
