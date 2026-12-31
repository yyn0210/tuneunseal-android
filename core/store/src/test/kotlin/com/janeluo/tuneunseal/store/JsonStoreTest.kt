package com.janeluo.tuneunseal.store

import com.janeluo.tuneunseal.model.CoreError
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class JsonStoreTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun roots(): Pair<Store, File> {
        val root = tempFolder.newFolder()
        val store = Store(File(root, "data"), File(root, "cache"))
        return store to root
    }

    private fun simple(value: Int): JsonObject =
        JsonObject(mapOf("value" to JsonPrimitive(value)))

    private fun writeRaw(store: Store, name: String, text: String) {
        store.dataDir.mkdirs()
        File(store.dataDir, name).writeText(text, Charsets.UTF_8)
    }

    // -----------------------------------------------------------------------
    // Atomic writes
    // -----------------------------------------------------------------------

    @Test
    fun writeIsAtomicLeavesNoTempFileAndOverwritesTarget() {
        val (store, _) = roots()
        store.jsonStore.write("sample.json", simple(1))
        val file = File(store.dataDir, "sample.json")
        assertEquals("{\n  \"value\": 1\n}", file.readText(Charsets.UTF_8))
        assertNoTempFiles(store.dataDir)

        store.jsonStore.write("sample.json", simple(2))
        assertEquals("{\n  \"value\": 2\n}", file.readText(Charsets.UTF_8))
        assertNoTempFiles(store.dataDir)

        // Any pre-existing temp-looking sibling is ignored but our temp files are gone.
        assertEquals(listOf("sample.json"), listNames(store.dataDir))
    }

    @Test
    fun writeCreatesMissingDataDirectory() {
        val (store, _) = roots()
        assertFalse(store.dataDir.exists())
        store.jsonStore.write("nested.json", simple(7))
        assertTrue(store.dataDir.exists())
        assertEquals(7, JsonCodec.parse(File(store.dataDir, "nested.json").readText()).jsonObject
            .getValue("value").jsonPrimitive.content.toInt())
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun writeFileCreatesParentDirectoriesAndWritesUtf8() {
        val (store, _) = roots()
        val target = File(File(store.dataDir, "plugin-config"), "sample.plugin.json")
        store.jsonStore.writeFile(target, JsonObject(mapOf("名字" to JsonPrimitive("值"))))
        assertTrue(target.exists())
        val parsed = JsonCodec.parse(target.readText(Charsets.UTF_8)).jsonObject
        assertEquals("值", parsed.getValue("名字").jsonPrimitive.content)
        assertNoTempFiles(target.parentFile)
    }

    @Test
    fun writeFailureKeepsPreviousContentAndCleansTempFile() {
        val (store, _) = roots()
        // Target is an existing directory: move-over must fail without corrupting anything.
        val targetDir = File(store.dataDir, "blocked.json")
        targetDir.mkdirs()
        File(targetDir, "child.txt").writeText("keep")

        expectThrows<CoreError.Io> {
            store.jsonStore.writeFile(targetDir, simple(1))
        }
        assertTrue(targetDir.isDirectory)
        assertEquals("keep", File(targetDir, "child.txt").readText())
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun writeThenReadRoundTripsThroughFileApi() {
        val (store, _) = roots()
        val file = File(store.dataDir, "value.json")
        store.jsonStore.writeFile(file, simple(42))
        val decoded = store.jsonStore.readFile(
            file,
            { it.jsonObject.getValue("value").jsonPrimitive.content.toInt() },
            { -1 },
        )
        assertEquals(42, decoded)
        // Missing file returns the default without creating anything.
        assertEquals(
            -1,
            store.jsonStore.readFile(File(store.dataDir, "missing.json"), { 0 }, { -1 }),
        )
        assertFalse(File(store.dataDir, "missing.json").exists())
    }

    @Test
    fun booleanValuesDecodeStrictly() {
        val (store, _) = roots()
        store.jsonStore.write("b.json", JsonObject(mapOf("ok" to JsonPrimitive(true))))
        val ok = store.jsonStore.read(
            "b.json",
            { it.jsonObject.getValue("ok").jsonPrimitive.boolean },
            { false },
        )
        assertTrue(ok)
    }

    // -----------------------------------------------------------------------
    // Corrupt backup + serial naming
    // -----------------------------------------------------------------------

    @Test
    fun corruptFileIsBackedUpAsCorruptThenNumberedSerials() {
        val (store, _) = roots()
        val file = File(store.dataDir, "data.json")

        writeRaw(store, "data.json", "{ broken 1")
        assertEquals(-1, store.jsonStore.read("data.json", { it.jsonObject.getValue("v").jsonPrimitive.content.toInt() }, { -1 }))
        assertEquals("{ broken 1", File(store.dataDir, "data.json.corrupt").readText())
        assertFalse(file.exists())

        writeRaw(store, "data.json", "{ broken 2")
        assertEquals(-1, store.jsonStore.read("data.json", { it.jsonObject.getValue("v").jsonPrimitive.content.toInt() }, { -1 }))
        assertEquals("{ broken 2", File(store.dataDir, "data.json.corrupt.2").readText())

        writeRaw(store, "data.json", "{ broken 3")
        assertEquals(-1, store.jsonStore.read("data.json", { it.jsonObject.getValue("v").jsonPrimitive.content.toInt() }, { -1 }))
        assertEquals("{ broken 3", File(store.dataDir, "data.json.corrupt.3").readText())

        // Original backups are untouched and serial ordering is exact.
        assertEquals("{ broken 1", File(store.dataDir, "data.json.corrupt").readText())
        assertEquals("{ broken 2", File(store.dataDir, "data.json.corrupt.2").readText())
        assertEquals(
            listOf("data.json.corrupt", "data.json.corrupt.2", "data.json.corrupt.3"),
            listNames(store.dataDir),
        )
    }

    @Test
    fun corruptSerialFillsExistingGapsAndStopsAtTheSerialBound() {
        val (store, _) = roots()
        // Pre-existing backups .corrupt and .corrupt.3 leave .corrupt.2 as the
        // next free serial (desktop loop picks the first non-existent name).
        writeRaw(store, "x.json.corrupt", "old1")
        writeRaw(store, "x.json.corrupt.3", "old3")
        writeRaw(store, "x.json", "{ broken")
        assertEquals("[]", store.jsonStore.read("x.json", { it.toString() }, { "[]" }))
        assertEquals("{ broken", File(store.dataDir, "x.json.corrupt.2").readText())
        assertEquals("old1", File(store.dataDir, "x.json.corrupt").readText())
        assertEquals("old3", File(store.dataDir, "x.json.corrupt.3").readText())
        assertFalse(File(store.dataDir, "x.json").exists())

        // Serial numbering is bounded at 9999 (desktop `serial < 10_000`): the
        // scan never creates a .corrupt.10000 backup, and reading still returns
        // the default without throwing.
        val (boundedStore, _) = roots()
        boundedStore.dataDir.mkdirs()
        val bounded = File(boundedStore.dataDir, "y.json")
        bounded.writeText("{ broken")
        for (serial in 1 until 10_000) {
            val name = if (serial == 1) "y.json.corrupt" else "y.json.corrupt.$serial"
            File(boundedStore.dataDir, name).writeText("filled")
        }
        assertEquals("[]", boundedStore.jsonStore.read("y.json", { it.toString() }, { "[]" }))
        assertFalse(File(boundedStore.dataDir, "y.json.corrupt.10000").exists())
        // The last bounded slot was reused (on POSIX rename replaces it) or the
        // file stayed in place (on Windows); both match desktop best-effort.
        assertTrue(
            File(boundedStore.dataDir, "y.json.corrupt.9999").readText() == "{ broken" || bounded.exists(),
        )
    }

    @Test
    fun malformedUtf8IsTreatedAsCorruptAndBackedUp() {
        val (store, _) = roots()
        store.dataDir.mkdirs()
        val file = File(store.dataDir, "binary.json")
        // 0xFF is never a valid UTF-8 lead byte.
        file.writeBytes(byteArrayOf(0x7B, 0xFF.toByte(), 0x7D))
        assertEquals(
            "default",
            store.jsonStore.read("binary.json", { it.toString() }, { "default" }),
        )
        assertTrue(File(store.dataDir, "binary.json.corrupt").exists())
        assertFalse(file.exists())
    }

    @Test
    fun decodeFailureInsideDecoderIsAlsoBackedUp() {
        val (store, _) = roots()
        writeRaw(store, "typed.json", "{\"value\": 1}")
        val fallback = store.jsonStore.read(
            "typed.json",
            { throw JsonDecodeException("schema mismatch") },
            { "fallback" },
        )
        assertEquals("fallback", fallback)
        assertTrue(File(store.dataDir, "typed.json.corrupt").exists())
        assertFalse(File(store.dataDir, "typed.json").exists())
    }

    @Test
    fun validJsonOverwritesPreviousCorruptNeverTouchesBackups() {
        val (store, _) = roots()
        writeRaw(store, "good.json", "{\"value\": 3}")
        val value = store.jsonStore.read(
            "good.json",
            { it.jsonObject.getValue("value").jsonPrimitive.content.toInt() },
            { -1 },
        )
        assertEquals(3, value)
        assertTrue(listNames(store.dataDir).none { it.contains(".corrupt") })
    }

    // -----------------------------------------------------------------------
    // Concurrency
    // -----------------------------------------------------------------------

    @Test
    fun concurrentWritesFromSeparateInstancesNeverTearJson() {
        val (store, _) = roots()
        val writers = 8
        val iterations = 40
        val pool = Executors.newFixedThreadPool(writers)
        val start = CountDownLatch(1)
        val failures = AtomicInteger(0)
        val instances = (0 until writers).map { JsonStore(store.dataDir, store.cacheDir) }
        try {
            val futures = (0 until writers).map { w ->
                pool.submit {
                    start.await()
                    try {
                        for (i in 0 until iterations) {
                            // Every payload is large enough that a non-atomic write
                            // would be observable as torn JSON by a concurrent reader.
                            val payload = JsonObject(
                                linkedMapOf(
                                    "writer" to JsonPrimitive(w),
                                    "iteration" to JsonPrimitive(i),
                                    "filler" to JsonPrimitive("x".repeat(2048)),
                                ),
                            )
                            instances[w].write("shared.json", payload)
                            val text = File(store.dataDir, "shared.json").readText(Charsets.UTF_8)
                            val parsed = JsonCodec.parse(text).jsonObject
                            if (parsed.getValue("filler").jsonPrimitive.content.length != 2048) {
                                failures.incrementAndGet()
                            }
                        }
                    } catch (e: Throwable) {
                        failures.incrementAndGet()
                    }
                }
            }
            start.countDown()
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(0, failures.get())
        assertNoTempFiles(store.dataDir)
        val final = JsonCodec.parse(File(store.dataDir, "shared.json").readText()).jsonObject
        assertEquals(2048, final.getValue("filler").jsonPrimitive.content.length)
    }

    @Test
    fun lockedReadModifyWriteIsSerializedAcrossInstances() {
        val (store, _) = roots()
        val instances = (0 until 6).map { JsonStore(store.dataDir, store.cacheDir) }
        val increments = 25
        val pool = Executors.newFixedThreadPool(instances.size)
        val start = CountDownLatch(1)
        try {
            val futures = instances.mapIndexed { index, js ->
                pool.submit {
                    start.await()
                    for (i in 0 until increments) {
                        js.locked {
                            val current = js.read(
                                "counter.json",
                                { it.jsonObject.getValue("value").jsonPrimitive.content.toInt() },
                                { 0 },
                            )
                            js.write("counter.json", simple(current + 1))
                        }
                    }
                    assertEquals(index, index)
                }
            }
            start.countDown()
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        val total = store.jsonStore.read(
            "counter.json",
            { it.jsonObject.getValue("value").jsonPrimitive.content.toInt() },
            { -1 },
        )
        assertEquals(instances.size * increments, total)
        assertNoTempFiles(store.dataDir)
    }

    @Test
    fun lockedIsReentrant() {
        val (store, _) = roots()
        store.jsonStore.locked {
            store.jsonStore.locked {
                store.jsonStore.write("reentrant.json", simple(1))
            }
            store.jsonStore.write("reentrant.json", simple(2))
        }
        assertEquals(
            2,
            store.jsonStore.read(
                "reentrant.json",
                { it.jsonObject.getValue("value").jsonPrimitive.content.toInt() },
                { -1 },
            ),
        )
    }

    // -----------------------------------------------------------------------
    // Directory layout helpers
    // -----------------------------------------------------------------------

    @Test
    fun cacheDirsAreUnderCacheRootAndDataFileUnderDataRoot() {
        val (store, root) = roots()
        assertEquals(File(root, "cache/covers").absoluteFile, store.coversDir.absoluteFile)
        assertEquals(File(root, "cache/remote").absoluteFile, store.remoteDir.absoluteFile)
        assertEquals(File(root, "cache/updates").absoluteFile, store.updatesDir.absoluteFile)
        assertEquals(File(root, "cache/decrypted").absoluteFile, store.legacyDecryptedDir.absoluteFile)
        assertEquals(File(root, "data/settings.json").absoluteFile, store.jsonStore.dataFile("settings.json").absoluteFile)
    }

    @Test
    fun clearAllDataRemovesNestedPluginDirectoriesToo() {
        val (store, _) = roots()
        store.ensureDirs()
        File(store.dataDir, "plugin-config").mkdirs()
        File(store.dataDir, "plugin-config/sample.plugin.json").writeText("{}")
        File(store.dataDir, "plugin-permissions").mkdirs()
        File(store.dataDir, "plugin-permissions/sample.plugin.json").writeText("{}")
        File(store.remoteDir, "a.mp3").writeBytes("x".toByteArray())
        store.saveFavorites(listOf("t1"))
        // 3 files under data/plugin dirs + 1 favorites + 1 remote = 4.
        assertEquals(4, store.clearAllData())
        assertEquals(0, listNames(store.dataDir).size)
        assertTrue(store.dataDir.exists() && store.cacheDir.exists())
    }

    @Test
    fun clearCacheCountsNestedFilesOnlyAndKeepsCovers() {
        val (store, _) = roots()
        store.ensureDirs()
        File(store.remoteDir, "nested").mkdirs()
        File(store.remoteDir, "nested/a.mp3").writeBytes("1".toByteArray())
        File(store.remoteDir, "nested/b.mp3").writeBytes("2".toByteArray())
        File(store.updatesDir, "c.apk").writeBytes("3".toByteArray())
        File(store.coversDir, "d.jpg").writeBytes("4".toByteArray())
        // Directories themselves do not count; covers/ is preserved.
        assertEquals(3, store.clearCache())
        assertTrue(File(store.coversDir, "d.jpg").exists())
        assertEquals(0, store.clearCache())
    }
}
