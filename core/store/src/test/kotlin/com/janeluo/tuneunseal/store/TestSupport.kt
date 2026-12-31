package com.janeluo.tuneunseal.store

import org.junit.Assert.fail
import java.io.File

inline fun <reified T : Throwable> expectThrows(block: () -> Unit): T {
    try {
        block()
    } catch (e: Throwable) {
        if (e is T) return e
        throw AssertionError("期望 ${T::class.java.simpleName}，实际为 ${e::class.java.simpleName}: ${e.message}", e)
    }
    fail("期望抛出 ${T::class.java.simpleName}，但未抛出异常")
    throw AssertionError("unreachable")
}

/** Marker object used to resolve test resources from the test class loader. */
internal object TestSupport

/** Load a public, harmless JSON fixture from `src/test/resources/fixtures`. */
fun fixtureText(name: String): String {
    val stream = TestSupport::class.java.classLoader?.getResourceAsStream("fixtures/$name")
        ?: throw AssertionError("缺少 fixture: $name")
    return stream.use { it.readBytes().toString(Charsets.UTF_8) }
}

/** Copy a fixture into [dataDir] under [targetName]. */
fun installFixture(dataDir: File, fixtureName: String, targetName: String) {
    dataDir.mkdirs()
    File(dataDir, targetName).writeBytes(fixtureText(fixtureName).toByteArray(Charsets.UTF_8))
}

/** Names (without paths) inside [dir], sorted for deterministic assertions. */
fun listNames(dir: File): List<String> = dir.list()?.sorted() ?: emptyList()

/** Assert no temp files from atomic writes are left behind in [dir]. */
fun assertNoTempFiles(dir: File) {
    val leftovers = listNames(dir).filter { it.contains(".tmp-") }
    if (leftovers.isNotEmpty()) throw AssertionError("残留临时文件: $leftovers")
}
