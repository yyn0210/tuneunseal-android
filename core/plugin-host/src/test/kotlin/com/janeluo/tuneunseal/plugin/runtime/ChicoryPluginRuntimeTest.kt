package com.janeluo.tuneunseal.plugin.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * JVM-side contract tests for the Chicory plugin runtime using tiny synthetic
 * WASM fixtures under `src/test/resources/wasm/`. The real TuneUnseal plugins
 * are exercised only by the on-device spike (`SpikeInstrumentedTest`).
 */
class ChicoryPluginRuntimeTest {

    private fun fixture(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("wasm/$name.wasm")
            ?.use { it.readBytes() }
            ?: error("missing fixture wasm/$name.wasm")

    private fun runtime(
        fixture: String,
        limits: PluginRuntimeLimits = PluginRuntimeLimits(),
        ports: PluginHostPorts = PluginHostPorts(),
    ): ChicoryPluginRuntime = ChicoryPluginRuntime(fixture(fixture), limits, ports)

    @Test
    fun echoAbiReturnsSuccessEnvelope() {
        val rt = runtime("echo_abi")
        assertEquals(1, rt.declaredMemoryInitialPages)
        assertEquals(1024, rt.enforcedMemoryMaximumPages)
        assertEquals(64L, rt.limits.memoryLimitMiB)

        val response = rt.call("search", """{"query":"周杰伦","limit":5}""")
        assertTrue(response.ok)
        assertNotNull(response.dataJson)
        assertEquals("""{"echo":"ok"}""", response.dataJson)
        assertTrue(response.stats.totalNanos > 0)
        assertTrue(response.stats.guestCallNanos > 0)
        assertEquals(1, response.stats.peakMemoryPages)
    }

    @Test
    fun pluginErrorEnvelopeIsReturnedNotThrown() {
        val response = runtime("error_envelope").call("search", "{}")
        assertFalse(response.ok)
        assertEquals("sample_error", response.error?.code)
        assertEquals("sample failure", response.error?.message)
    }

    @Test
    fun malformedEnvelopesAreRejected() {
        val missingData = expectFailure(PluginFailureKind.ENVELOPE_INVALID) {
            runtime("bad_envelope").call("search", "{}")
        }
        assertTrue(missingData.message!!.contains("data"))

        val badJson = expectFailure(PluginFailureKind.ENVELOPE_INVALID) {
            runtime("bad_json").call("search", "{}")
        }
        assertTrue(badJson.message!!.contains("JSON"))
    }

    @Test
    fun missingEntryPointIsAbiViolation() {
        val e = expectFailure(PluginFailureKind.ABI_VIOLATION) {
            runtime("missing_export").call("search", "{}")
        }
        assertTrue(e.message!!.contains("tuneunseal_call"))
    }

    @Test
    fun invalidWasmAndInvalidInputAreRejected() {
        expectFailure(PluginFailureKind.INVALID_MODULE) {
            ChicoryPluginRuntime("not-a-wasm".toByteArray())
        }
        val rt = runtime("echo_abi")
        expectFailure(PluginFailureKind.INVALID_INPUT) { rt.call("", "{}") }
        expectFailure(PluginFailureKind.INVALID_INPUT) { rt.call("search", "not-json") }
    }

    @Test
    fun offlineHttpStubReturnsHostOfflineEnvelope() {
        val response = runtime("host_echo").call("search", "{}")
        assertFalse(response.ok)
        assertEquals("host_offline", response.error?.code)
        assertEquals(1, response.stats.httpRequestCount)
        assertEquals(1, response.stats.hostCallCount)
    }

    @Test
    fun customHttpHostReceivesRequestJson() {
        var captured: String? = null
        val ports = PluginHostPorts(
            http = PluginHttpHost { requestJson ->
                captured = requestJson
                """{"ok":true,"data":{"status":200}}"""
            },
        )
        val response = runtime("host_echo", ports = ports).call("search", "{}")
        assertTrue(response.ok)
        assertEquals("""{"status":200}""", response.dataJson)
        assertEquals("""{"method":"GET","url":"https://example.invalid/"}""", captured)
    }

    @Test
    fun logAndConfigStubsAreWired() {
        val response = runtime("log_config").call("search", "{}")
        assertTrue(response.ok)
        assertEquals("""{"logged":true}""", response.dataJson)
        assertTrue(response.logs.contains("[info] hello-from-guest"))
        assertEquals(2, response.stats.hostCallCount)
    }

    @Test
    fun oversizedLogLineIsTruncatedUtf8SafelyWithoutFailingCall() {
        val short = runtime("log_once").call("search", """{"m":"hello"}""")
        assertTrue(short.ok)
        assertEquals(listOf("""[info] {"m":"hello"}"""), short.logs)

        val limit = 32
        val longInput = """{"m":"${"a".repeat(20)}${"中文字符".repeat(8)}"}"""
        val result = runtime("log_once", limits = PluginRuntimeLimits(maxLogMessageBytes = limit))
            .call("search", longInput)
        assertTrue("err=${result.error}", result.ok)
        val line = result.logs.single()
        assertTrue("bytes=${line.toByteArray().size}", line.toByteArray().size <= limit)
        assertTrue(line, line.endsWith("…(已截断)"))
        assertFalse("replacement char in $line", line.contains('\uFFFD'))

        // A pathologically small limit still never fails the call or exceeds the cap.
        val tiny = runtime("log_once", limits = PluginRuntimeLimits(maxLogMessageBytes = 8))
            .call("search", """{"m":"hello"}""")
        assertTrue("err=${tiny.error}", tiny.ok)
        assertTrue(tiny.logs.single().toByteArray().size <= 8)
    }

    @Test
    fun logBufferBoundsEntriesAndBytesWithTruncationMarker() {
        val entries = runtime("log_loop").call("search", """{"m":"hello"}""")
        assertTrue("err=${entries.error}", entries.ok)
        assertEquals(200, entries.logs.size)
        assertEquals("(日志过多，已截断)", entries.logs.last())
        assertTrue(entries.logs.dropLast(1).all { it == """[info] {"m":"hello"}""" })

        val longText = """{"m":"${"y".repeat(1000)}"}"""
        val bytes = runtime("log_loop").call("search", longText)
        assertTrue("err=${bytes.error}", bytes.ok)
        assertEquals("(日志过多，已截断)", bytes.logs.last())
        assertTrue("entries=${bytes.logs.size}", bytes.logs.size < 200)
        val totalBytes = bytes.logs.sumOf { it.toByteArray().size }
        assertTrue("bytes=$totalBytes", totalBytes <= PluginRuntimeLimits.DEFAULT_MAX_LOG_BYTES)
        assertTrue(bytes.logs.dropLast(1).all { it.startsWith("[info] ") })
    }

    @Test
    fun secretAndFileHostStubsDenyByDefault() {
        // Both stubs declare (i32, i32) -> i32 in the same import module.
        val secret = runtime("secret_get").call("search", "{}")
        assertEquals("permission_denied", secret.error?.code)
        val file = runtime("file_request").call("search", "{}")
        assertEquals("permission_denied", file.error?.code)
    }

    @Test
    fun eachCallGetsAFreshInstance() {
        val rt = runtime("stateful")
        val first = rt.call("search", "{}")
        val second = rt.call("search", "{}")
        assertEquals("""{"count":1}""", first.dataJson)
        // A reused instance would report count=2 here.
        assertEquals("""{"count":1}""", second.dataJson)
    }

    @Test
    fun infiniteLoopTimesOutAndRuntimeKeepsWorking() {
        assertEquals(30_000L, PluginRuntimeLimits().timeoutMillis)
        val looping = runtime("infinite_loop")
        val started = System.nanoTime()
        val e = expectFailure(PluginFailureKind.TIMEOUT) {
            looping.call("search", "{}", timeoutMillis = 300)
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(e.message!!.contains("plugin call timeout"))
        assertTrue(e.message!!.contains("300"))
        assertTrue("timeout took ${elapsedMs}ms", elapsedMs in 250..5_000)

        // A timed-out call must not poison later invocations.
        assertTrue(runtime("echo_abi").call("search", "{}").ok)
        expectFailure(PluginFailureKind.TIMEOUT) {
            looping.call("search", "{}", timeoutMillis = 150)
        }
        assertTrue(runtime("echo_abi").call("search", "{}").ok)
    }

    @Test
    fun memoryGrowthPastLimitTrapsWithReadableError() {
        val rt = runtime("memory_hog")
        assertEquals(1, rt.declaredMemoryInitialPages)
        assertEquals(1024, rt.enforcedMemoryMaximumPages)
        val e = expectFailure(PluginFailureKind.TRAP) { rt.call("search", "{}", timeoutMillis = 20_000) }
        assertTrue(e.message!!, e.message!!.contains("plugin trap"))
        assertTrue(e.message!!, e.message!!.contains("64 MiB"))

        // Also verify a small override is honoured (Time + memory both bounded).
        val small = ChicoryPluginRuntime(
            fixture("memory_hog"),
            PluginRuntimeLimits(memoryLimitBytes = 8L * 1024 * 1024),
        )
        assertEquals(128, small.enforcedMemoryMaximumPages)
        val smallError = expectFailure(PluginFailureKind.TRAP) {
            small.call("search", "{}", timeoutMillis = 10_000)
        }
        assertTrue(smallError.message!!, smallError.message!!.contains("8 MiB"))
    }

    private fun expectFailure(kind: PluginFailureKind, block: () -> Unit): PluginCallException {
        try {
            block()
        } catch (e: PluginCallException) {
            assertEquals(e.message, kind, e.kind)
            return e
        }
        fail("expected PluginCallException($kind)")
        throw AssertionError("unreachable")
    }
}
