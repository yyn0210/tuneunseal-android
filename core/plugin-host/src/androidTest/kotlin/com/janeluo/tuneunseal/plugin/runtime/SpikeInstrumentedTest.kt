package com.janeluo.tuneunseal.plugin.runtime

import android.os.Build
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Chicory 1.7.5 / ART spike for M0.
 *
 * Real `.tupkg` packages are staged into the androidTest assets only when the
 * local Gradle property `-PspikeDir=<local plugin dist dir>` is passed; they
 * are never committed to the repository. Every staged package is discovered at
 * runtime, labelled anonymously as `plugin-1..N`, and measured against a single
 * generic call threshold (`spikeThresholdMs` instrumentation argument, default
 * [DEFAULT_CALL_THRESHOLD_MS]). Without the property this test is skipped.
 *
 * The report is written to the instrumentation package's external files dir
 * (`adb pull /sdcard/Android/data/<test-pkg>/files/spike-report.json`) and to
 * its internal files dir, and is also visible in logcat under the tag
 * `TuneUnsealSpike`.
 */
@RunWith(AndroidJUnit4::class)
class SpikeInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context

    private data class PluginPackage(
        val assetName: String,
        val tupkgBytes: ByteArray,
        val manifestJson: String,
        val wasmBytes: ByteArray,
    )

    private data class CallOutcome(
        val record: JSONObject,
        val response: PluginCallResponse?,
        val failure: Throwable?,
    )

    private data class InvariantResult(
        val ok: Boolean,
        val detail: String,
    )

    @Test
    fun runChicoryArtSpike() {
        val assetNames = context.assets.list("spike").orEmpty().toList()
        val tupkgAssets = assetNames.filter { it.endsWith(".tupkg") }.sorted()
        assumeTrue(
            "No local .tupkg packages staged; run with -PspikeDir=<local plugin dist dir>",
            tupkgAssets.isNotEmpty(),
        )
        val thresholdMs = spikeThresholdMs()

        val startedAt = utcNow()
        val report = JSONObject()
        report.put("schema", "tuneunseal.chicory-spike.v1")
        report.put("startedAtUtc", startedAt)
        report.put("chicoryVersion", "1.7.5")
        report.put("callThresholdMs", thresholdMs)

        val runtime = Runtime.getRuntime()
        val device = JSONObject()
            .put("manufacturer", Build.MANUFACTURER)
            .put("model", Build.MODEL)
            .put("device", Build.DEVICE)
            .put("fingerprint", Build.FINGERPRINT)
            .put("sdkInt", Build.VERSION.SDK_INT)
            .put("release", Build.VERSION.RELEASE)
            .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            .put("runtimeMaxMemoryBytes", runtime.maxMemory())
            .put("runtimeTotalMemoryBytesBefore", runtime.totalMemory())
        report.put("device", device)

        val limits = PluginRuntimeLimits()
        report.put(
            "limits",
            JSONObject()
                .put("timeoutMillis", limits.timeoutMillis)
                .put("memoryLimitBytes", limits.memoryLimitBytes)
                .put("memoryLimitPages", limits.memoryLimitPages)
                .put("maxRequestBytes", limits.maxRequestBytes)
                .put("maxResultBytes", limits.maxResultBytes),
        )

        val failures = ArrayList<String>()
        val thresholdResult = LinkedHashMap<String, Boolean>()
        val pssBeforeAll = Debug.getPss()
        report.put("pssBeforeAllKb", pssBeforeAll)

        // ---- Discovered local packages: parse / instantiate / call timings ----
        // Packages are labelled only by discovery order; no package identity is
        // hardcoded in this public test harness.
        val pluginsJson = JSONArray()
        for ((index, assetName) in tupkgAssets.withIndex()) {
            val label = "plugin-${index + 1}"
            val pluginReport = measurePlugin(label, assetName, thresholdMs, failures)
            pluginsJson.put(pluginReport)
            thresholdResult[label] =
                pluginReport.optJSONObject("summary")?.optBoolean("allCallsWithinThreshold", false) ?: false
        }
        report.put("plugins", pluginsJson)
        report.put("thresholdsAllMet", thresholdResult.values.all { it })

        // ---- Synthetic invariants on the device ----
        val invariants = JSONObject()
        val invariantFailures = ArrayList<String>()

        // 1) Per-call fresh Instance / WasiPreview1 isolation.
        val isolation = verifyIsolation()
        invariants.put("isolation", isolation.second)
        if (!isolation.first) invariantFailures.add("isolation: ${isolation.second}")

        // 2) host stub: http_request -> fixed host_offline envelope.
        val offlineHost = verifyOfflineHttpStub()
        invariants.put("offlineHttpStub", offlineHost.second)
        if (!offlineHost.first) invariantFailures.add("offlineHttpStub: ${offlineHost.second}")

        // 3) Configurable timeout / interrupt, recovery, and default 30 s timeout.
        val timeoutChecks = verifyTimeout()
        invariants.put("timeout", timeoutChecks.second)
        if (!timeoutChecks.first) invariantFailures.add("timeout: ${timeoutChecks.second}")

        // 4) 64 MiB linear memory limit + grow failure trap mapping.
        val memoryCheck = verifyMemoryLimit()
        invariants.put("memoryLimit", memoryCheck.second)
        if (!memoryCheck.first) invariantFailures.add("memoryLimit: ${memoryCheck.second}")

        report.put("invariants", invariants)
        report.put("pssAfterAllKb", Debug.getPss())
        report.put("runtimeTotalMemoryBytesAfter", runtime.totalMemory())
        report.put("thresholdResults", JSONObject(thresholdResult))
        report.put("failures", JSONArray(failures + invariantFailures))
        report.put("finishedAtUtc", utcNow())

        val text = report.toString(2)
        val (externalPath, internalPath) = writeReport(text)
        report.put("reportExternalPath", externalPath)
        report.put("reportInternalPath", internalPath)
        Log.i(TAG, "SPIKE_REPORT_BEGIN")
        Log.i(TAG, report.toString())
        Log.i(TAG, "SPIKE_REPORT_END")
        Log.i(TAG, "report paths: external=$externalPath internal=$internalPath")

        assertTrue("invariants failed: $invariantFailures", invariantFailures.isEmpty())
        assertTrue("spike failures: $failures", failures.isEmpty())
    }

    private fun measurePlugin(
        pluginId: String,
        assetName: String,
        thresholdMs: Double,
        failures: MutableList<String>,
    ): JSONObject {
        val result = JSONObject().put("id", pluginId)
        val pkg = try {
            val bytes = context.assets.open("spike/$assetName").use { it.readBytes() }
            val packageBytes = unzipTupkg(assetName, bytes)
            result.put("tupkgBytes", bytes.size)
            result.put("tupkgSha256", sha256Hex(bytes))
            result.put("manifest", JSONObject(packageBytes.manifestJson))
            result.put("wasmBytes", packageBytes.wasmBytes.size)
            result.put("wasmSha256", sha256Hex(packageBytes.wasmBytes))
            packageBytes
        } catch (t: Throwable) {
            result.put("error", "load failed: ${t.javaClass.simpleName}: ${t.message}")
            failures.add("$pluginId load failed: ${t.message}")
            return result
        }

        val parseRuns = JSONArray()
        val calls = JSONArray()
        val callDurations = ArrayList<Double>()
        val pssBefore = Debug.getPss()
        result.put("pssBeforeKb", pssBefore)
        var peakPages = 0
        var errorEnvelopes = 0
        var successEnvelopes = 0
        var runtimeErrors = 0

        val params = """{"query":"周杰伦","limit":5}"""
        for (cycle in 1..PARSE_RUNS) {
            try {
                val rt = ChicoryPluginRuntime(pkg.wasmBytes)
                parseRuns.put(ms(rt.parseNanos))
                for (callIndex in 1..CALLS_PER_RUNTIME) {
                    val label = if (callIndex == 1) "cold" else "warm"
                    val outcome = timedCall(rt, params, rt.limits.timeoutMillis)
                    val record = outcome.record
                        .put("cycle", cycle)
                        .put("callIndex", callIndex)
                        .put("label", label)
                    calls.put(record)
                    val response = outcome.response
                    if (response != null) {
                        if (response.ok) successEnvelopes++ else errorEnvelopes++
                        peakPages = maxOf(peakPages, response.stats.peakMemoryPages)
                        val totalMs = response.stats.totalNanos / 1_000_000.0
                        callDurations.add(totalMs)
                    } else {
                        runtimeErrors++
                        failures.add(
                            "$pluginId cycle=$cycle call=$callIndex runtime failure: " +
                                "${outcome.failure?.javaClass?.simpleName}: ${outcome.failure?.message}",
                        )
                    }
                }
            } catch (t: Throwable) {
                runtimeErrors++
                failures.add("$pluginId cycle=$cycle runtime failure: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        result.put("parseRunsMs", parseRuns)
        result.put("pssAfterKb", Debug.getPss())
        result.put("calls", calls)

        val summary = JSONObject()
            .put("callCount", calls.length())
            .put("successEnvelopeCount", successEnvelopes)
            .put("errorEnvelopeCount", errorEnvelopes)
            .put("runtimeErrorCount", runtimeErrors)
            .put("memoryPeakPagesMax", peakPages)
            .put("thresholdMs", thresholdMs)
        if (callDurations.isNotEmpty()) {
            val sorted = callDurations.sorted()
            val median = if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2.0
            summary
                .put("totalMsMin", round3(sorted.first()))
                .put("totalMsMedian", round3(median))
                .put("totalMsMax", round3(sorted.last()))
                .put("allCallsWithinThreshold", sorted.last() <= thresholdMs)
                .put("medianWithinThreshold", median <= thresholdMs)
        } else {
            summary
                .put("allCallsWithinThreshold", false)
                .put("medianWithinThreshold", false)
        }
        result.put("summary", summary)
        return result
    }

    private fun timedCall(runtime: ChicoryPluginRuntime, params: String, timeoutMillis: Long): CallOutcome {
        val pssBefore = Debug.getPss()
        val started = System.nanoTime()
        val record = JSONObject()
        try {
            val response = runtime.call("search", params, timeoutMillis)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
            record
                .put("ok", response.ok)
                .put("elapsedWallMs", round3(elapsedMs))
                .put("totalMs", round3(response.stats.totalNanos / 1_000_000.0))
                .put("instanceBuildMs", round3(response.stats.instanceBuildNanos / 1_000_000.0))
                .put("guestCallMs", round3(response.stats.guestCallNanos / 1_000_000.0))
                .put("peakMemoryPages", response.stats.peakMemoryPages)
                .put("httpRequestCount", response.stats.httpRequestCount)
                .put("hostCallCount", response.stats.hostCallCount)
                .put("pssBeforeKb", pssBefore)
                .put("pssAfterKb", Debug.getPss())
            if (response.ok) {
                val data = response.dataJson.orEmpty()
                record.put("dataLength", data.length)
                record.put("dataPreview", data.take(240))
            } else {
                record.put("errorCode", response.error?.code)
                record.put("errorMessage", response.error?.message)
            }
            return CallOutcome(record, response, null)
        } catch (t: Throwable) {
            val elapsedMs = (System.nanoTime() - started) / 1_000_000.0
            record
                .put("ok", false)
                .put("runtimeException", t.javaClass.simpleName)
                .put("message", t.message)
                .put("elapsedWallMs", round3(elapsedMs))
                .put("pssBeforeKb", pssBefore)
                .put("pssAfterKb", Debug.getPss())
            return CallOutcome(record, null, t)
        }
    }

    private fun verifyIsolation(): Pair<Boolean, JSONObject> {
        val wasm = readTestAsset("wasm/stateful.wasm")
        val rt = ChicoryPluginRuntime(wasm)
        val first = rt.call("search", "{}")
        val second = rt.call("search", "{}")
        val ok = first.dataJson == """{"count":1}""" && second.dataJson == """{"count":1}"""
        val detail = JSONObject()
            .put("firstData", first.dataJson)
            .put("secondData", second.dataJson)
            .put("freshInstancePerCall", ok)
        return ok to detail
    }

    private fun verifyOfflineHttpStub(): Pair<Boolean, JSONObject> {
        val wasm = readTestAsset("wasm/host_echo.wasm")
        val rt = ChicoryPluginRuntime(wasm)
        val response = rt.call("search", "{}")
        val ok = !response.ok &&
            response.error?.code == "host_offline" &&
            response.stats.httpRequestCount == 1
        val detail = JSONObject()
            .put("hostEnvelope", OfflinePluginHttpHost.ENVELOPE)
            .put("responseOk", response.ok)
            .put("errorCode", response.error?.code)
            .put("errorMessage", response.error?.message)
            .put("httpRequestCount", response.stats.httpRequestCount)
        return ok to detail
    }

    private fun verifyTimeout(): Pair<Boolean, JSONObject> {
        val loopBytes = readTestAsset("wasm/infinite_loop.wasm")
        val echoBytes = readTestAsset("wasm/echo_abi.wasm")
        val detail = JSONObject()
        detail.put("defaultTimeoutMillis", PluginRuntimeLimits().timeoutMillis)

        val configurableMs = 1_500L
        val loop = ChicoryPluginRuntime(loopBytes)
        val overrideStarted = System.nanoTime()
        val overrideError = runCatching { loop.call("search", "{}", timeoutMillis = configurableMs) }.exceptionOrNull()
        val overrideElapsed = (System.nanoTime() - overrideStarted) / 1_000_000.0
        val overrideMessage = overrideError?.message.orEmpty()
        val overrideOk = overrideError is PluginCallException &&
            overrideError.kind == PluginFailureKind.TIMEOUT &&
            overrideMessage.contains("plugin call timeout") &&
            overrideElapsed < 10_000.0
        detail.put(
            "configurable",
            JSONObject()
                .put("requestedTimeoutMs", configurableMs)
                .put("elapsedMs", round3(overrideElapsed))
                .put("exception", overrideError?.javaClass?.simpleName)
                .put("message", overrideMessage)
                .put("ok", overrideOk),
        )

        // Later calls must still work after a timed-out invocation.
        val echo = ChicoryPluginRuntime(echoBytes)
        val afterOverride = runCatching { echo.call("search", "{}") }.getOrNull()
        val laterWorks = afterOverride?.ok == true
        detail.put("laterCallsWorkAfterTimeout", laterWorks)

        // Default 30 s timeout: verify the production default actually interrupts.
        val defaultStarted = System.nanoTime()
        val defaultError = runCatching { loop.call("search", "{}") }.exceptionOrNull()
        val defaultElapsed = (System.nanoTime() - defaultStarted) / 1_000_000.0
        val defaultMessage = defaultError?.message.orEmpty()
        val defaultOk = defaultError is PluginCallException &&
            defaultError.kind == PluginFailureKind.TIMEOUT &&
            defaultMessage.contains("plugin call timeout") &&
            defaultElapsed in 29_000.0..35_000.0
        detail.put(
            "default",
            JSONObject()
                .put("requestedTimeoutMs", PluginRuntimeLimits().timeoutMillis)
                .put("elapsedMs", round3(defaultElapsed))
                .put("exception", defaultError?.javaClass?.simpleName)
                .put("message", defaultMessage)
                .put("ok", defaultOk),
        )

        val afterDefault = runCatching { echo.call("search", "{}") }.getOrNull()?.ok == true
        detail.put("laterCallsWorkAfterDefaultTimeout", afterDefault)

        val ok = overrideOk && laterWorks && defaultOk && afterDefault
        return ok to detail
    }

    private fun verifyMemoryLimit(): Pair<Boolean, JSONObject> {
        val hogBytes = readTestAsset("wasm/memory_hog.wasm")
        val rt = ChicoryPluginRuntime(hogBytes)
        val pssBefore = Debug.getPss()
        val started = System.nanoTime()
        val error = runCatching { rt.call("search", "{}", timeoutMillis = 20_000) }.exceptionOrNull()
        val elapsed = (System.nanoTime() - started) / 1_000_000.0
        val message = error?.message.orEmpty()
        val ok = error is PluginCallException &&
            error.kind == PluginFailureKind.TRAP &&
            message.contains("plugin trap") &&
            message.contains("64 MiB") &&
            rt.enforcedMemoryMaximumPages == 1024
        val detail = JSONObject()
            .put("memoryLimitMiB", rt.limits.memoryLimitMiB)
            .put("enforcedMaxPages", rt.enforcedMemoryMaximumPages)
            .put("elapsedMs", round3(elapsed))
            .put("exception", error?.javaClass?.simpleName)
            .put("failureKind", (error as? PluginCallException)?.kind?.name)
            .put("message", message)
            .put("pssBeforeKb", pssBefore)
            .put("pssAfterKb", Debug.getPss())
            .put("ok", ok)
        return ok to detail
    }

    private fun unzipTupkg(assetName: String, bytes: ByteArray): PluginPackage {
        var manifest: String? = null
        var wasm: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when (entry.name) {
                    "plugin.json" -> manifest = zip.readBytes().toString(Charsets.UTF_8)
                    "plugin.wasm" -> wasm = zip.readBytes()
                }
            }
        }
        return PluginPackage(
            assetName = assetName,
            tupkgBytes = bytes,
            manifestJson = manifest ?: error("$assetName missing plugin.json"),
            wasmBytes = wasm ?: error("$assetName missing plugin.wasm"),
        )
    }

    private fun readTestAsset(path: String): ByteArray =
        context.assets.open(path).use { it.readBytes() }

    private fun spikeThresholdMs(): Double {
        val raw = InstrumentationRegistry.getArguments().getString(ARG_THRESHOLD_MS)?.trim()
        val configured = raw?.toDoubleOrNull()
        return if (configured != null && configured > 0.0) configured else DEFAULT_CALL_THRESHOLD_MS
    }

    private fun writeReport(text: String): Pair<String?, String> {
        val internal = File(context.filesDir, "spike-report.json")
        internal.writeText(text, Charsets.UTF_8)
        val externalDir = context.getExternalFilesDir(null)
        val external = externalDir?.let { File(it, "spike-report.json").also { f -> f.writeText(text, Charsets.UTF_8) } }
        return external?.absolutePath to internal.absolutePath
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun ms(nanos: Long): Double = round3(nanos / 1_000_000.0)

    private fun round3(value: Double): Double = Math.round(value * 1000.0) / 1000.0

    private fun utcNow(): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }

    companion object {
        private const val TAG = "TuneUnsealSpike"
        private const val PARSE_RUNS = 3
        private const val CALLS_PER_RUNTIME = 2
        private const val ARG_THRESHOLD_MS = "spikeThresholdMs"
        private const val DEFAULT_CALL_THRESHOLD_MS = 1_500.0
    }
}
