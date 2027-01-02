package com.janeluo.tuneunseal.online

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import com.janeluo.tuneunseal.model.isSafTreeUri
import java.io.File
import java.io.IOException
import java.util.Random
import java.util.concurrent.atomic.AtomicLong

/**
 * Android download destinations for M5 (OS-07):
 * - API 29+: `MediaStore.Downloads` collection under `Download/TuneUnseal`
 *   (no storage permission);
 * - custom SAF tree URI with persistable read/write grant;
 * - API 28 / fallback: app-private `filesDir/downloads` ([FileDownloadDirectory]).
 *
 * MediaStore/SAF cannot embed covers from a content stream, so downloads are
 * staged as a local `.part` file in the app cache (cover embedding happens
 * there), then copied into the destination under a unique non-overwriting name.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class MediaStoreDownloadDirectory(
    context: Context,
    private val subDir: String = DEFAULT_DOWNLOAD_SUBDIR,
) : DownloadDirectory {
    private val appContext = context.applicationContext

    private val relativePath: String =
        "${Environment.DIRECTORY_DOWNLOADS}/$subDir/"

    override val displayName: String
        get() = "${Environment.DIRECTORY_DOWNLOADS}/$subDir"

    override fun ensureReady() {
        if (Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED) {
            throw OnlineException("外部存储不可用，无法保存到下载目录")
        }
    }

    override fun createTempFile(): File = createStagingTempFile(appContext)

    override fun publish(tempFile: File, stem: String, ext: String): PublishedDownload =
        synchronized(PUBLISH_LOCK) {
            val resolver = appContext.contentResolver
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            var lastError: String? = null
            for (attempt in 0 until 8) {
                val allocator = UniqueDownloadNameAllocator { existingNames(resolver, collection) }
                val name = allocator.allocate(stem, ext)
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, audioMimeForExt(ext))
                    put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = try {
                    resolver.insert(collection, values)
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                    null
                }
                if (uri == null) {
                    lastError = lastError ?: "无法创建下载文件"
                    continue
                }
                try {
                    // The provider may auto-rename a duplicate DISPLAY_NAME; read
                    // the final name so the UI reports the real file.
                    val actualName = displayNameOf(resolver, uri) ?: name
                    val out = resolver.openOutputStream(uri) ?: throw IOException("无法打开输出流")
                    out.use { output ->
                        tempFile.inputStream().use { input -> input.copyTo(output) }
                    }
                    val done = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, done, null, null)
                    try {
                        tempFile.delete()
                    } catch (_: Exception) {
                    }
                    return@synchronized PublishedDownload(actualName, uri.toString())
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                    runCatching { resolver.delete(uri, null, null) }
                }
            }
            throw OnlineException("保存下载文件失败：${lastError ?: "未知错误"}")
        }

    private fun displayNameOf(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun existingNames(resolver: ContentResolver, collection: Uri): Set<String> {
        val names = HashSet<String>()
        try {
            val projection = arrayOf(MediaStore.Downloads.DISPLAY_NAME)
            val selection = "${MediaStore.Downloads.RELATIVE_PATH}=?"
            resolver.query(
                collection,
                projection,
                selection,
                arrayOf(relativePath),
                null,
            )?.use { cursor ->
                val index = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                if (index >= 0) {
                    while (cursor.moveToNext()) {
                        cursor.getString(index)?.let { names.add(it) }
                    }
                }
            }
        } catch (_: Exception) {
            // A provider without RELATIVE_PATH support: fall back to create-and-retry.
        }
        return names
    }
}

/** Custom SAF tree download destination (`ACTION_OPEN_DOCUMENT_TREE` + persisted grant). */
class SafTreeDownloadDirectory(
    context: Context,
    private val treeUri: String,
) : DownloadDirectory {
    private val appContext = context.applicationContext
    private val parsedUri: Uri = treeUri.toUri()

    override val displayName: String
        get() = decodeSafTreeDisplay(treeUri)

    private fun treeRoot(): DocumentFile {
        val root = DocumentFile.fromTreeUri(appContext, parsedUri)
        if (root == null || !root.exists() || !root.isDirectory) {
            throw OnlineException("无法访问下载目录：$treeUri")
        }
        return root
    }

    override fun ensureReady() {
        if (!isSafTreeUri(treeUri)) {
            throw OnlineException("下载目录无效：必须选择文件夹")
        }
        val perms = appContext.contentResolver.persistedUriPermissions
        val granted = perms.any { perm ->
            perm.uri == parsedUri && perm.isReadPermission && perm.isWritePermission
        }
        if (!granted) {
            throw OnlineException("下载目录授权已失效，请重新选择下载目录")
        }
        treeRoot()
    }

    override fun createTempFile(): File = createStagingTempFile(appContext)

    override fun publish(tempFile: File, stem: String, ext: String): PublishedDownload =
        synchronized(PUBLISH_LOCK) {
            val root = treeRoot()
            val resolver = appContext.contentResolver
            var lastError: String? = null
            for (attempt in 0 until 8) {
                val existing = root.listFiles()
                    .mapNotNull { it.name?.takeIf { n -> n.isNotBlank() } }
                    .toSet()
                val name = UniqueDownloadNameAllocator { existing }.allocate(stem, ext)
                var doc: DocumentFile? = null
                try {
                    doc = root.createFile(audioMimeForExt(ext), name)
                        ?: throw IOException("无法创建文件")
                    val out = resolver.openOutputStream(doc.uri, "w")
                        ?: throw IOException("无法打开输出流")
                    out.use { output ->
                        tempFile.inputStream().use { input -> input.copyTo(output) }
                    }
                    val finalName = doc.name ?: name
                    try {
                        tempFile.delete()
                    } catch (_: Exception) {
                    }
                    return@synchronized PublishedDownload(finalName, doc.uri.toString())
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                    runCatching { doc?.delete() }
                }
            }
            throw OnlineException("保存下载文件失败：${lastError ?: "未知错误"}")
        }
}

/**
 * Serializes name allocation + destination creation across concurrent
 * downloads so in-process parallel tasks never allocate the same display name
 * (MediaStore/SAF have no hard-link/exclusive-create primitive).
 */
private val PUBLISH_LOCK = Any()

/**
 * Resolve the effective download destination for [downloadDir] on this device.
 * An unsupported persisted custom value falls back to the platform default.
 */
fun resolveDownloadDirectory(context: Context, downloadDir: String): DownloadDirectory {
    val appContext = context.applicationContext
    val plan = planDownloadDir(
        downloadDir = downloadDir,
        sdkInt = Build.VERSION.SDK_INT,
        filesDirPath = appContext.filesDir.path,
    )
    return when (plan.mode) {
        DownloadDirMode.SAF_TREE -> SafTreeDownloadDirectory(appContext, plan.treeUri!!)
        DownloadDirMode.MEDIA_STORE_DEFAULT -> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                plan.customRequestedButIgnored ||
                Environment.getExternalStorageState() != Environment.MEDIA_MOUNTED
            ) {
                FileDownloadDirectory(File(appContext.filesDir, "downloads"))
            } else {
                MediaStoreDownloadDirectory(appContext)
            }
        }
        DownloadDirMode.APP_PRIVATE_FALLBACK ->
            FileDownloadDirectory(File(appContext.filesDir, "downloads"))
    }
}

private val tempCounter = AtomicLong(0)
private val tempRandom = Random()

/** Local staging `.part` file used by MediaStore/SAF destinations before publish. */
internal fun createStagingTempFile(appContext: Context): File {
    val dir = File(appContext.cacheDir, STAGING_TEMP_DIR)
    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
        throw OnlineException("无法创建临时下载目录（${dir.path}）：无法创建目录")
    }
    for (attempt in 0 until 128) {
        val token = fnv1a64Hex(
            System.nanoTime().toString(),
            tempCounter.incrementAndGet().toString(),
            tempRandom.nextLong().toString(),
        )
        val file = File(dir, ".tuneunseal-$token.part")
        try {
            if (file.createNewFile()) return file
        } catch (e: Exception) {
            throw OnlineException("无法创建临时下载文件：${e.message ?: e.javaClass.simpleName}")
        }
    }
    throw OnlineException("无法创建临时下载文件：无法分配唯一临时文件名")
}

private const val STAGING_TEMP_DIR = "online-download-tmp"
