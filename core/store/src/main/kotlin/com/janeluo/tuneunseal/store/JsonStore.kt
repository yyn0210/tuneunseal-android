package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.CoreError
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Comparator
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Directory name of the fallback download folder inside the data directory. */
const val FALLBACK_DOWNLOAD_DIR_NAME: String = "downloads"

/**
 * JSON persistence kernel (desktop v0.6.1 `Store` I/O layer, parity SY-07).
 *
 * Responsibilities:
 * - own the injectable [dataDir] / [cacheDir] roots (no environment
 *   variables; Android passes app-private `filesDir` / `cacheDir`);
 * - atomic file writes: serialize pretty JSON, write to a unique temp file in
 *   the same directory, fsync, then rename over the target (temp file removed
 *   on failure);
 * - corrupt-file recovery: invalid JSON / schema / unreadable files are moved
 *   aside to `<name>.corrupt` (then `<name>.corrupt.2` ... `.corrupt.9999`)
 *   and the caller's default is returned;
 * - serialize concurrent reads and writes with a reentrant lock shared by all
 *   [JsonStore] instances pointing at the same [dataDir];
 * - directory layout maintenance ([ensureDirs], [clearCache], [clearAllData]).
 *
 * The low-level API works on [JsonElement]; typed accessors live in [Store]
 * and [ModelJson].
 */
class JsonStore(dataDir: File, cacheDir: File) {

    /** Application data root (JSON files, plugin data, downloads). */
    val dataDir: File = dataDir.absoluteFile

    /** Cache root (`covers/`, `remote/`, `updates/`). */
    val cacheDir: File = cacheDir.absoluteFile

    private val lock: ReentrantLock = lockFor(this.dataDir)

    /** Album cover cache directory (`<cacheDir>/covers`). */
    val coversDir: File get() = File(cacheDir, "covers")

    /** Host-downloaded online audio cache (`<cacheDir>/remote`). */
    val remoteDir: File get() = File(cacheDir, "remote")

    /** Downloaded update packages cache (`<cacheDir>/updates`). */
    val updatesDir: File get() = File(cacheDir, "updates")

    /**
     * Legacy decrypted-audio directory (`<cacheDir>/decrypted`) written by
     * versions before 0.6.0. It is never created or read; [ensureDirs]
     * removes it on startup and [clearCache] reports/removes it on demand.
     */
    val legacyDecryptedDir: File get() = File(cacheDir, "decrypted")

    /** Absolute file under [dataDir] for a top-level JSON file name. */
    fun dataFile(fileName: String): File = File(dataDir, fileName)

    /** Run [block] while holding this store's I/O lock (reentrant). */
    fun <T> locked(block: () -> T): T = lock.withLock(block)

    // -----------------------------------------------------------------------
    // Reading
    // -----------------------------------------------------------------------

    /**
     * Read and decode [fileName] from [dataDir].
     *
     * Missing file -> [default]. Invalid JSON, schema mismatch or an
     * unreadable file -> the original is backed up as `.corrupt` and
     * [default] is returned. Never throws for corrupt data (matching desktop
     * `Store::read_json`).
     */
    fun <T> read(fileName: String, decode: (JsonElement) -> T, default: () -> T): T =
        readFile(dataFile(fileName), decode, default)

    /** [read] for an arbitrary file path (plugin config/permission files). */
    fun <T> readFile(file: File, decode: (JsonElement) -> T, default: () -> T): T = lock.withLock {
        val bytes: ByteArray = try {
            Files.readAllBytes(file.toPath())
        } catch (_: NoSuchFileException) {
            return default()
        } catch (_: IOException) {
            backupCorruptLocked(file)
            return default()
        }
        val text: String = try {
            decodeUtf8Strict(bytes)
        } catch (_: CharacterCodingException) {
            backupCorruptLocked(file)
            return default()
        }
        val element: JsonElement = try {
            JsonCodec.parse(text)
        } catch (_: Exception) {
            backupCorruptLocked(file)
            return default()
        }
        try {
            decode(element)
        } catch (_: JsonDecodeException) {
            backupCorruptLocked(file)
            default()
        }
    }

    // -----------------------------------------------------------------------
    // Writing
    // -----------------------------------------------------------------------

    /**
     * Atomically write [element] as pretty JSON to [fileName] under [dataDir].
     *
     * Concurrent writes are serialized. On I/O failure the temp file is
     * removed and [CoreError.Io] is thrown; the previous target content stays
     * intact.
     */
    fun write(fileName: String, element: JsonElement) = writeFile(dataFile(fileName), element)

    /** Atomically write [element] as pretty JSON to an arbitrary [file]. */
    fun writeFile(file: File, element: JsonElement) {
        val text = JsonCodec.encode(element)
        lock.withLock {
            val target = file.absoluteFile
            val parent = target.parentFile ?: File(".").absoluteFile
            try {
                Files.createDirectories(parent.toPath())
            } catch (e: IOException) {
                throw CoreError.io(e)
            }
            val seq = TMP_SEQ.incrementAndGet()
            val tmp = File(
                parent,
                ".${target.name}.tmp-$PROCESS_TOKEN-${System.currentTimeMillis()}-$seq",
            )
            try {
                FileOutputStream(tmp).use { out ->
                    out.write(text.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                    out.fd.sync()
                }
                moveReplace(tmp.toPath(), target.toPath())
            } catch (e: IOException) {
                tmp.delete()
                throw CoreError.io(e)
            }
        }
    }

    // -----------------------------------------------------------------------
    // Corrupt-file backup
    // -----------------------------------------------------------------------

    /**
     * Best-effort backup of a corrupt file: rename it to `<name>.corrupt`,
     * or `<name>.corrupt.2`, `.corrupt.3` ... when earlier backups exist
     * (same naming and 9999 serial bound as desktop `backup_corrupt`).
     */
    fun backupCorrupt(file: File) = lock.withLock { backupCorruptLocked(file) }

    private fun backupCorruptLocked(file: File) {
        val name = file.name
        if (name.isEmpty()) return
        val dir = file.absoluteFile.parentFile ?: return
        var target = File(dir, "$name.corrupt")
        var serial = 2
        while (target.exists() && serial < MAX_CORRUPT_SERIAL) {
            target = File(dir, "$name.corrupt.$serial")
            serial += 1
        }
        try {
            Files.move(file.toPath(), target.toPath())
        } catch (_: IOException) {
            // Best effort: desktop ignores backup failures and returns defaults.
        }
    }

    // -----------------------------------------------------------------------
    // Directory layout
    // -----------------------------------------------------------------------

    /**
     * Ensure [dataDir] and the cache layout (`remote/`, `covers/`, `updates/`)
     * exist and remove the legacy `cache/decrypted` directory if present.
     * Active caches under `remote/` are preserved.
     */
    fun ensureDirs() = lock.withLock {
        try {
            Files.createDirectories(dataDir.toPath())
            for (dir in listOf(remoteDir, coversDir, updatesDir)) {
                Files.createDirectories(dir.toPath())
            }
            val legacy = legacyDecryptedDir
            if (legacy.exists()) {
                try {
                    deleteTree(legacy.toPath())
                } catch (_: NoSuchFileException) {
                }
            }
        } catch (e: IOException) {
            throw CoreError.io(e)
        }
    }

    /**
     * Delete legacy decrypted audio, remote audio caches and update-package
     * caches. Covers and all user data remain untouched. Returns the number
     * of removed files.
     */
    fun clearCache(): Int = lock.withLock {
        var removed = 0
        try {
            for (dir in listOf(legacyDecryptedDir, remoteDir, updatesDir)) {
                if (dir.exists()) {
                    removed += countFiles(dir)
                    try {
                        deleteTree(dir.toPath())
                    } catch (_: NoSuchFileException) {
                    }
                }
            }
        } catch (e: IOException) {
            throw CoreError.io(e)
        }
        removed
    }

    /**
     * Delete all local user data and caches managed by the app while
     * preserving the fallback downloads folder (`<dataDir>/downloads`).
     * Source audio files outside the app directories are never touched.
     * Directories are recreated so the app keeps running cleanly. Returns the
     * number of removed files.
     */
    fun clearAllData(): Int = lock.withLock {
        try {
            var removed = removeDirContentsExcept(dataDir, setOf(FALLBACK_DOWNLOAD_DIR_NAME))
            if (!samePath(cacheDir, dataDir)) {
                removed += removeDirContentsExcept(cacheDir, emptySet())
            }
            Files.createDirectories(dataDir.toPath())
            Files.createDirectories(cacheDir.toPath())
            removed
        } catch (e: IOException) {
            throw CoreError.io(e)
        }
    }

    // -----------------------------------------------------------------------
    // Internal helpers
    // -----------------------------------------------------------------------

    private fun removeDirContentsExcept(dir: File, preserve: Set<String>): Int {
        if (!dir.exists()) return 0
        val entries = dir.listFiles() ?: run {
            if (!dir.exists()) return 0
            throw IOException("无法读取目录：${dir.path}")
        }
        var removed = 0
        for (entry in entries) {
            if (entry.name in preserve) continue
            val path = entry.toPath()
            if (Files.isDirectory(path)) {
                removed += countFiles(entry)
                try {
                    deleteTree(path)
                } catch (_: NoSuchFileException) {
                }
            } else {
                removed += 1
                Files.deleteIfExists(path)
            }
        }
        return removed
    }

    private fun countFiles(dir: File): Int {
        if (!dir.exists()) return 0
        val root = dir.toPath()
        return try {
            Files.walk(root).use { stream ->
                stream.filter { it != root && !Files.isDirectory(it) }.count().toInt()
            }
        } catch (_: IOException) {
            0
        }
    }

    private fun deleteTree(root: Path) {
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private fun moveReplace(source: Path, target: Path) {
        try {
            Files.move(
                source,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            // Some Windows filesystems reject ATOMIC_MOVE when the target
            // exists; fall back to a plain replace in the same directory.
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
            } else {
                throw e
            }
        }
    }

    private fun samePath(a: File, b: File): Boolean {
        val pa = a.toPath().toAbsolutePath().normalize()
        val pb = b.toPath().toAbsolutePath().normalize()
        if (pa == pb) return true
        return try {
            pa.toRealPath() == pb.toRealPath()
        } catch (_: IOException) {
            false
        }
    }

    companion object {
        private const val MAX_CORRUPT_SERIAL = 10_000
        private val TMP_SEQ = AtomicLong(0L)
        private val PROCESS_TOKEN: String = UUID.randomUUID().toString().take(8)
        private val LOCKS = ConcurrentHashMap<String, ReentrantLock>()

        private fun lockFor(dataDir: File): ReentrantLock {
            val key = dataDir.toPath().toAbsolutePath().normalize()
                .toString()
                .lowercase(Locale.ROOT)
            return LOCKS.computeIfAbsent(key) { ReentrantLock() }
        }

        private fun decodeUtf8Strict(bytes: ByteArray): String {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return decoder.decode(ByteBuffer.wrap(bytes)).toString()
        }
    }
}
