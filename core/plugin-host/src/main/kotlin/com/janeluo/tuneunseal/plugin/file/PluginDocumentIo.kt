package com.janeluo.tuneunseal.plugin.file

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

enum class DocEntryKind(val wire: String) {
    FILE("file"),
    DIR("dir"),
    SYMLINK("symlink"),
    UNKNOWN("unknown"),
}

data class DocEntry(val name: String, val kind: DocEntryKind, val size: Long)

/** Error raised by document I/O with a host-facing error code. */
class DocumentIoException(val code: String, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Abstract document tree rooted at one granted directory. Relative paths are
 * pre-validated by the host (no `.`, `..`, separators, control chars);
 * implementations must still prevent symlink escapes.
 */
interface PluginDocumentIo {
    fun rootLabel(): String
    fun exists(rel: List<String>): Boolean
    fun isDirectory(rel: List<String>): Boolean
    fun read(rel: List<String>, maxBytes: Int): ByteArray
    fun write(rel: List<String>, bytes: ByteArray)
    fun list(rel: List<String>, limit: Int): List<DocEntry>
}

/** Maps a granted directory string (SAF tree URI or app-private file URI/path) to an I/O root. */
fun interface PluginDocumentIoProvider {
    /** Returns null when the root is missing, unreadable or not a directory. */
    fun open(root: String): PluginDocumentIo?
}

/** Validate a grant directory root and report why it cannot be used (null = usable). */
fun interface GrantDirectoryChecker {
    fun check(directory: String): String?
}

/** Local filesystem document I/O (app-private directories and JVM tests). */
class FileDocumentIo(private val rootDir: File) : PluginDocumentIo {
    private val rootCanonical: File = try {
        rootDir.canonicalFile
    } catch (e: Exception) {
        throw DocumentIoException("io_error", "无法解析授权目录：${e.message}", e)
    }

    override fun rootLabel(): String = rootCanonical.absolutePath

    private fun resolve(rel: List<String>, mustExist: Boolean): File {
        var current = rootCanonical
        for (segment in rel) {
            if (segment.isEmpty() || segment == "." || segment == ".." ||
                segment.contains('/') || segment.contains('\\') || segment.contains('\u0000')
            ) {
                throw DocumentIoException("path_not_allowed", "路径包含非法分段")
            }
            val next = File(current, segment)
            try {
                if (next.exists()) {
                    val canonical = next.canonicalFile
                    if (!canonical.path.startsWith(rootCanonical.path + File.separator) && canonical != rootCanonical) {
                        throw DocumentIoException("path_not_allowed", "路径越出授权目录")
                    }
                    if (Files.isSymbolicLink(next.toPath())) {
                        throw DocumentIoException("path_not_allowed", "不允许通过符号链接访问授权目录外的内容")
                    }
                }
            } catch (e: DocumentIoException) {
                throw e
            } catch (e: Exception) {
                throw DocumentIoException("io_error", "无法检查路径：${e.message}", e)
            }
            current = next
        }
        if (mustExist && !current.exists()) throw DocumentIoException("not_found", "文件不存在")
        return current
    }

    override fun exists(rel: List<String>): Boolean = try { resolve(rel, false).exists() } catch (_: Exception) { false }
    override fun isDirectory(rel: List<String>): Boolean = try {
        val f = resolve(rel, true)
        f.isDirectory && f.canonicalFile == f.absoluteFile
    } catch (_: Exception) { false }

    override fun read(rel: List<String>, maxBytes: Int): ByteArray {
        val file = resolve(rel, mustExist = true)
        if (!file.isFile || Files.isSymbolicLink(file.toPath())) {
            throw DocumentIoException("invalid_request", "目标不是文件")
        }
        if (file.length() > maxBytes.toLong()) {
            throw DocumentIoException("file_too_large", "文件超过大小上限（${maxBytes / (1024 * 1024)} MB）")
        }
        return try {
            file.inputStream().use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) {
                        throw DocumentIoException("file_too_large", "文件超过大小上限（${maxBytes / (1024 * 1024)} MB）")
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: DocumentIoException) {
            throw e
        } catch (e: Exception) {
            throw DocumentIoException("io_error", "读取文件失败：${e.message}", e)
        }
    }

    override fun write(rel: List<String>, bytes: ByteArray) {
        if (rel.isEmpty()) throw DocumentIoException("path_not_allowed", "不能写入授权根目录本身")
        val target = resolve(rel, mustExist = false)
        if (target.exists() && Files.isSymbolicLink(target.toPath())) {
            throw DocumentIoException("path_not_allowed", "不允许通过符号链接写入")
        }
        if (target.exists() && target.isDirectory) {
            throw DocumentIoException("invalid_request", "目标是一个目录")
        }
        val parent = target.parentFile ?: throw DocumentIoException("path_not_allowed", "无效路径")
        try {
            Files.createDirectories(parent.toPath())
            val parentCanonical = parent.canonicalFile
            if (!parentCanonical.path.startsWith(rootCanonical.path + File.separator) && parentCanonical != rootCanonical) {
                throw DocumentIoException("path_not_allowed", "父目录越出授权目录")
            }
        } catch (e: DocumentIoException) {
            throw e
        } catch (e: Exception) {
            throw DocumentIoException("io_error", "创建目录失败：${e.message}", e)
        }
        val tmp = File(parent, ".${target.name}.tmp-${System.nanoTime()}")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: Exception) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw DocumentIoException("io_error", "写入文件失败：${e.message}", e)
        }
    }

    override fun list(rel: List<String>, limit: Int): List<DocEntry> {
        val dir = resolve(rel, mustExist = true)
        if (!dir.isDirectory) throw DocumentIoException("invalid_request", "目标不是目录")
        val children = dir.listFiles() ?: throw DocumentIoException("io_error", "无法列出目录")
        return children.sortedBy { it.name }.take(limit).map { child ->
            val kind = when {
                Files.isSymbolicLink(child.toPath()) -> DocEntryKind.SYMLINK
                child.isDirectory -> DocEntryKind.DIR
                child.isFile -> DocEntryKind.FILE
                else -> DocEntryKind.UNKNOWN
            }
            DocEntry(child.name, kind, if (kind == DocEntryKind.FILE) child.length() else 0L)
        }
    }

    companion object {
        fun fromPath(path: String): FileDocumentIo {
            val file = when {
                path.startsWith("file://") -> File(Uri.parse(path).path ?: throw DocumentIoException("path_not_allowed", "无效文件 URI"))
                else -> File(path)
            }
            if (!file.exists() || !file.isDirectory) {
                throw DocumentIoException("path_not_allowed", "授权目录不存在或不是目录")
            }
            return FileDocumentIo(file)
        }
    }
}

/** SAF tree-URI document I/O backed by `DocumentFile`/`ContentResolver`. */
class AndroidSafDocumentIo(
    private val context: Context,
    private val treeUri: String,
) : PluginDocumentIo {
    private val root: DocumentFile = try {
        DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
    } catch (e: Exception) {
        null
    } ?: throw DocumentIoException("path_not_allowed", "无法打开授权目录")

    override fun rootLabel(): String = treeUri

    private fun resolve(rel: List<String>, mustExist: Boolean): DocumentFile? {
        var current = root
        for (segment in rel) {
            if (segment.isEmpty() || segment == "." || segment == ".." ||
                segment.contains('/') || segment.contains('\\') || segment.contains('\u0000')
            ) {
                throw DocumentIoException("path_not_allowed", "路径包含非法分段")
            }
            val next = current.findFile(segment)
            if (next == null) {
                if (mustExist) throw DocumentIoException("not_found", "文件不存在")
                return null
            }
            current = next
        }
        return current
    }

    override fun exists(rel: List<String>): Boolean = try { resolve(rel, true) != null } catch (_: Exception) { false }
    override fun isDirectory(rel: List<String>): Boolean = try { resolve(rel, true)?.isDirectory == true } catch (_: Exception) { false }

    override fun read(rel: List<String>, maxBytes: Int): ByteArray {
        val doc = resolve(rel, true) ?: throw DocumentIoException("not_found", "文件不存在")
        if (!doc.isFile) throw DocumentIoException("invalid_request", "目标不是文件")
        if (doc.length() > maxBytes.toLong()) {
            throw DocumentIoException("file_too_large", "文件超过大小上限（${maxBytes / (1024 * 1024)} MB）")
        }
        return try {
            val input = context.contentResolver.openInputStream(doc.uri)
                ?: throw DocumentIoException("io_error", "无法打开文件")
            input.use {
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = it.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) {
                        throw DocumentIoException("file_too_large", "文件超过大小上限（${maxBytes / (1024 * 1024)} MB）")
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (e: DocumentIoException) {
            throw e
        } catch (e: Exception) {
            throw DocumentIoException("io_error", "读取文件失败：${e.message}", e)
        }
    }

    override fun write(rel: List<String>, bytes: ByteArray) {
        if (rel.isEmpty()) throw DocumentIoException("path_not_allowed", "不能写入授权根目录本身")
        var parent = root
        for (segment in rel.dropLast(1)) {
            val next = parent.findFile(segment)
            parent = when {
                next == null -> parent.createDirectory(segment)
                    ?: throw DocumentIoException("io_error", "创建目录失败：$segment")
                next.isDirectory -> next
                else -> throw DocumentIoException("path_not_allowed", "路径中的父项不是目录：$segment")
            }
        }
        val name = rel.last()
        val existing = parent.findFile(name)
        if (existing != null && existing.isDirectory) throw DocumentIoException("invalid_request", "目标是一个目录")
        val tmp = parent.createFile("application/octet-stream", ".$name.tmp-${System.nanoTime()}")
            ?: throw DocumentIoException("io_error", "无法创建临时文件")
        try {
            context.contentResolver.openOutputStream(tmp.uri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: throw DocumentIoException("io_error", "无法写入临时文件")
            if (existing != null && existing.exists()) {
                val targetUri = existing.uri
                // SAF has no atomic replace; delete then rename the completed temp file.
                if (!existing.delete()) {
                    throw DocumentIoException("io_error", "无法覆盖已有文件")
                }
                if (!tmp.renameTo(name)) {
                    // Best-effort fallback: write directly into a new document with the target name.
                    val direct = parent.createFile("application/octet-stream", name)
                        ?: throw DocumentIoException("io_error", "无法创建目标文件")
                    context.contentResolver.openOutputStream(direct.uri, "wt")?.use { out ->
                        out.write(bytes); out.flush()
                    } ?: throw DocumentIoException("io_error", "无法写入目标文件")
                    tmp.delete()
                }
            } else {
                if (!tmp.renameTo(name)) {
                    throw DocumentIoException("io_error", "无法重命名临时文件")
                }
            }
        } catch (e: DocumentIoException) {
            tmp.delete()
            throw e
        } catch (e: Exception) {
            tmp.delete()
            throw DocumentIoException("io_error", "写入文件失败：${e.message}", e)
        }
    }

    override fun list(rel: List<String>, limit: Int): List<DocEntry> {
        val dir = resolve(rel, true) ?: throw DocumentIoException("not_found", "目录不存在")
        if (!dir.isDirectory) throw DocumentIoException("invalid_request", "目标不是目录")
        return dir.listFiles().sortedBy { it.name ?: "" }.take(limit).map { child ->
            val name = child.name ?: ""
            val kind = when {
                child.isDirectory -> DocEntryKind.DIR
                child.isFile -> DocEntryKind.FILE
                else -> DocEntryKind.UNKNOWN
            }
            DocEntry(name, kind, if (kind == DocEntryKind.FILE) child.length() else 0L)
        }
    }
}

/**
 * Production provider: SAF `content://` tree URIs use [AndroidSafDocumentIo];
 * `file://`/absolute grants are only allowed inside the app-private
 * `filesDir/plugin-files` area (never arbitrary external paths).
 */
class AndroidPluginDocumentIoProvider(private val context: Context) : PluginDocumentIoProvider, GrantDirectoryChecker {
    private val appPrivateBase: File = File(context.filesDir, "plugin-files").canonicalFile

    override fun open(root: String): PluginDocumentIo? {
        return try {
            if (root.startsWith("content://")) {
                val uri = Uri.parse(root)
                if (!isTreeUri(uri)) return null
                val docs = DocumentFile.fromTreeUri(context, uri)
                if (docs == null || !docs.exists() || !docs.isDirectory) return null
                AndroidSafDocumentIo(context, root)
            } else {
                val dir = privatePath(root) ?: return null
                if (!dir.exists() || !dir.isDirectory) return null
                FileDocumentIo(dir)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isTreeUri(uri: Uri): Boolean = try {
        DocumentsContract.isTreeUri(uri)
    } catch (_: Exception) {
        false
    }

    override fun check(directory: String): String? = try {
        if (directory.startsWith("content://")) {
            val uri = Uri.parse(directory)
            if (!isTreeUri(uri)) {
                "必须是系统目录选择器授权的 tree URI"
            } else {
                val docs = DocumentFile.fromTreeUri(context, uri)
                when {
                    docs == null || !docs.exists() -> "授权目录不存在"
                    !docs.isDirectory -> "授权目录不是目录"
                    else -> null
                }
            }
        } else {
            val dir = privatePath(directory)
            when {
                dir == null -> "系统路径授权仅允许应用私有 plugin-files 目录"
                !dir.exists() -> "授权目录不存在"
                !dir.isDirectory -> "授权目录不是目录"
                else -> null
            }
        }
    } catch (e: Exception) {
        "无法访问授权目录：${e.message}"
    }

    private fun privatePath(root: String): File? {
        val file = when {
            root.startsWith("file://") -> File(Uri.parse(root).path ?: return null)
            root.startsWith("/") -> File(root)
            else -> return null
        }
        val canonical = try { file.canonicalFile } catch (_: Exception) { return null }
        if (canonical == appPrivateBase || canonical.path.startsWith(appPrivateBase.path + File.separator)) {
            return canonical
        }
        return null
    }
}

/** In-memory provider used by tests and by debug tooling. */
class MapDocumentIoProvider : PluginDocumentIoProvider, GrantDirectoryChecker {
    private val roots = LinkedHashMap<String, PluginDocumentIo>()

    fun register(root: String, io: PluginDocumentIo) {
        roots[root] = io
    }

    override fun open(root: String): PluginDocumentIo? = roots[root]

    override fun check(directory: String): String? =
        if (roots.containsKey(directory)) null else "授权目录不存在"
}
