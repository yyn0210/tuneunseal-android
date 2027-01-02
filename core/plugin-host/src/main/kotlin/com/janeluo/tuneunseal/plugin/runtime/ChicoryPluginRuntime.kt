package com.janeluo.tuneunseal.plugin.runtime

import com.dylibso.chicory.log.Logger
import com.dylibso.chicory.runtime.ChicoryInterruptedException
import com.dylibso.chicory.runtime.ExportFunction
import com.dylibso.chicory.runtime.HostFunction
import com.dylibso.chicory.runtime.ImportValues
import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.Memory
import com.dylibso.chicory.runtime.TrapException
import com.dylibso.chicory.runtime.WasmFunctionHandle
import com.dylibso.chicory.wasi.WasiOptions
import com.dylibso.chicory.wasi.WasiPreview1
import com.dylibso.chicory.wasm.ChicoryException
import com.dylibso.chicory.wasm.Parser
import com.dylibso.chicory.wasm.WasmModule
import com.dylibso.chicory.wasm.types.MemoryLimits
import com.dylibso.chicory.wasm.types.ValueType
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Chicory 1.7.5 host for `wasm32-wasip1` TuneUnseal plugins (ABI v2).
 *
 * Isolation model (mirrors the desktop Wasmtime host):
 * - the parsed [WasmModule] is immutable and reused across calls;
 * - every `tuneunseal_call` gets a fresh [WasiPreview1] and a fresh
 *   [Instance] with no preopened directories, no environment variables, no
 *   arguments, discarded stdout/stderr and a 64 MiB linear-memory cap;
 * - the call runs on a dedicated worker thread; on timeout the thread is
 *   interrupted, which Chicory checks at function entry and backward branches
 *   (and its WASI `poll_oneoff` sleep is interruptible), then joined briefly.
 *
 * Thread-safe: no mutable state is shared between invocations.
 */
class ChicoryPluginRuntime(
    wasmBytes: ByteArray,
    val limits: PluginRuntimeLimits = PluginRuntimeLimits(),
    private val hostPorts: PluginHostPorts = PluginHostPorts(),
) {
    /** Parsed module, reused for every call. */
    val module: WasmModule

    /** Time spent parsing the module once (nanoseconds). */
    val parseNanos: Long

    /** Memory pages declared by the module (before host limits). */
    val declaredMemoryInitialPages: Int
    val declaredMemoryMaximumPages: Int

    /** Effective host-enforced memory bounds for the module's linear memory. */
    val enforcedMemoryInitialPages: Int
    val enforcedMemoryMaximumPages: Int

    val wasmSizeBytes: Int = wasmBytes.size

    private val enforcedMemoryLimits: MemoryLimits?

    init {
        if (wasmBytes.size < 8 ||
            wasmBytes[0] != 0x00.toByte() ||
            wasmBytes[1] != 0x61.toByte() ||
            wasmBytes[2] != 0x73.toByte() ||
            wasmBytes[3] != 0x6d.toByte()
        ) {
            throw PluginCallException(
                PluginFailureKind.INVALID_MODULE,
                "插件模块无效：缺少 \\0asm 魔数",
            )
        }

        val parseStart = System.nanoTime()
        module = try {
            Parser.parse(wasmBytes)
        } catch (e: Exception) {
            throw PluginCallException(
                PluginFailureKind.INVALID_MODULE,
                "解析 WASM 模块失败：${detail(e)}",
                e,
            )
        }
        parseNanos = System.nanoTime() - parseStart

        val memorySection = module.memorySection().orElse(null)
        if (memorySection != null && memorySection.memoryCount() > 0) {
            val declared = memorySection.getMemory(0).limits()
            declaredMemoryInitialPages = declared.initialPages()
            declaredMemoryMaximumPages = declared.maximumPages()
            if (declaredMemoryInitialPages > limits.memoryLimitPages) {
                throw PluginCallException(
                    PluginFailureKind.INVALID_MODULE,
                    "插件模块初始内存 $declaredMemoryInitialPages 页超过上限 ${limits.memoryLimitPages} 页" +
                        "（${limits.memoryLimitMiB} MiB）",
                )
            }
            enforcedMemoryInitialPages = declaredMemoryInitialPages
            enforcedMemoryMaximumPages = minOf(declaredMemoryMaximumPages, limits.memoryLimitPages)
            enforcedMemoryLimits = MemoryLimits(enforcedMemoryInitialPages, enforcedMemoryMaximumPages)
        } else {
            declaredMemoryInitialPages = 0
            declaredMemoryMaximumPages = 0
            enforcedMemoryInitialPages = 0
            enforcedMemoryMaximumPages = 0
            enforcedMemoryLimits = null
        }
    }

    /**
     * Calls `tuneunseal_call(method, paramsJson)` with a per-call timeout
     * override (defaults to [limits] timeout).
     *
     * Returns a parsed [PluginCallResponse] for both success and plugin error
     * envelopes; throws [PluginCallException] for runtime failures (timeout,
     * trap, invalid ABI/envelope, invalid input).
     */
    @JvmOverloads
    fun call(
        method: String,
        paramsJson: String = "null",
        timeoutMillis: Long = limits.timeoutMillis,
        pluginId: String = "",
        interactive: Boolean = true,
    ): PluginCallResponse {
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }

        val methodBytes = method.toByteArray(Charsets.UTF_8)
        val paramsBytes = paramsJson.toByteArray(Charsets.UTF_8)
        validateRequest(methodBytes, paramsBytes)

        val invocation = Invocation(methodBytes, paramsBytes, timeoutMillis, pluginId, interactive)
        val worker = Thread(Runnable { invocation.run() }, "tuneunseal-plugin-call").apply {
            isDaemon = true
        }
        worker.start()

        try {
            worker.join(timeoutMillis)
        } catch (e: InterruptedException) {
            worker.interrupt()
            Thread.currentThread().interrupt()
            throw PluginCallException(
                PluginFailureKind.INTERRUPTED,
                "插件调用已中断（调用线程被中断）",
                e,
            )
        }

        if (worker.isAlive) {
            invocation.timedOut.set(true)
            worker.interrupt()
            try {
                worker.join(INTERRUPT_GRACE_MILLIS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val stillRunning = worker.isAlive
            throw PluginCallException(
                PluginFailureKind.TIMEOUT,
                buildString {
                    append("插件调用超时（plugin call timeout，")
                    append(timeoutMillis)
                    append(" 毫秒）")
                    if (stillRunning) {
                        append("；执行线程未在 ")
                        append(INTERRUPT_GRACE_MILLIS)
                        append(" 毫秒宽限期内停止")
                    }
                },
            )
        }

        invocation.failure?.let { throw it }
        invocation.outcome?.let { return it }
        throw PluginCallException(PluginFailureKind.INTERNAL, "插件调用未产生结果")
    }

    /**
     * Diagnostic helper for the M0 spike: measures a full fresh instance build
     * (WASI + host imports + Instance with enforced memory limits).
     */
    fun measureInstantiateNanos(): Long {
        val start = System.nanoTime()
        val state = InvocationHostState(limits, hostPorts)
        val wasi = newWasi()
        try {
            val imports = buildImportValues(wasi, state)
            val builder = Instance.builder(module).withImportValues(imports)
            applyHostMemory(builder)
            builder.build()
        } catch (e: Throwable) {
            throw mapInstantiateFailure(e)
        } finally {
            wasi.close()
        }
        return System.nanoTime() - start
    }

    private fun validateRequest(methodBytes: ByteArray, paramsBytes: ByteArray) {
        if (methodBytes.isEmpty() || methodBytes.size > MAX_METHOD_BYTES) {
            throw PluginCallException(
                PluginFailureKind.INVALID_INPUT,
                "插件方法名不能为空且不能超过 $MAX_METHOD_BYTES 字节",
            )
        }
        val parsed = try {
            Json.parseToJsonElement(String(paramsBytes, Charsets.UTF_8))
        } catch (e: Exception) {
            throw PluginCallException(
                PluginFailureKind.INVALID_INPUT,
                "插件调用参数不是有效 JSON：${detail(e)}",
                e,
            )
        }
        if (parsed !is JsonObject) {
            throw PluginCallException(
                PluginFailureKind.INVALID_INPUT,
                "插件调用参数必须是 JSON 对象",
            )
        }
        val requestBytes = methodBytes.size.toLong() + paramsBytes.size.toLong()
        if (requestBytes > limits.maxRequestBytes) {
            throw PluginCallException(
                PluginFailureKind.INVALID_INPUT,
                "插件调用参数超过大小上限（${limits.maxRequestBytes} 字节）",
            )
        }
    }

    private inner class Invocation(
        private val methodBytes: ByteArray,
        private val paramsBytes: ByteArray,
        private val timeoutMillis: Long,
        private val pluginId: String,
        private val interactive: Boolean,
    ) : Runnable {
        val timedOut = AtomicBoolean(false)

        @Volatile
        var outcome: PluginCallResponse? = null

        @Volatile
        var failure: PluginCallException? = null

        override fun run() {
            try {
                outcome = execute()
            } catch (e: PluginCallException) {
                failure = e
            } catch (t: Throwable) {
                failure = mapGuestThrowable(t)
            } finally {
                // Never leak the interrupt flag into a reused executor thread.
                Thread.interrupted()
            }
        }

        private fun execute(): PluginCallResponse {
            val callStart = System.nanoTime()
            val ports = hostPorts.resolver?.resolve(
                PluginInvocation(
                    pluginId,
                    String(methodBytes, Charsets.UTF_8),
                    String(paramsBytes, Charsets.UTF_8),
                    interactive,
                ),
            ) ?: hostPorts
            val state = InvocationHostState(limits, ports)
            val wasi = newWasi()
            try {
                val imports = buildImportValues(wasi, state)
                val buildStart = System.nanoTime()
                val instance = try {
                    val builder = Instance.builder(module)
                        .withImportValues(imports)
                        .withInitialize(true)
                        .withStart(true)
                    applyHostMemory(builder)
                    builder.build()
                } catch (e: Throwable) {
                    throw mapInstantiateFailure(e)
                }
                val instanceBuildNanos = System.nanoTime() - buildStart

                val memory = try {
                    instance.exports().memory("memory")
                } catch (e: Throwable) {
                    throw PluginCallException(
                        PluginFailureKind.ABI_VIOLATION,
                        "插件缺少必需的导出：memory",
                        e,
                    )
                }
                val alloc = exportFunction(instance, "alloc")
                val free = exportFunction(instance, "free")
                val callFunction = exportFunction(instance, "tuneunseal_call")
                state.noteMemory(memory)

                val methodPtr = guestAlloc(alloc, memory, methodBytes.size, "方法名")
                memory.write(methodPtr, methodBytes, 0, methodBytes.size)
                val paramsPtr = guestAlloc(alloc, memory, paramsBytes.size, "调用参数")
                memory.write(paramsPtr, paramsBytes, 0, paramsBytes.size)

                val callStartNanos = System.nanoTime()
                val result: LongArray? = try {
                    callFunction.apply(
                        methodPtr.toLong(),
                        methodBytes.size.toLong(),
                        paramsPtr.toLong(),
                        paramsBytes.size.toLong(),
                    )
                } catch (e: Throwable) {
                    // Best-effort cleanup, then propagate the mapped guest failure.
                    bestEffortFree(free, methodPtr, methodBytes.size)
                    bestEffortFree(free, paramsPtr, paramsBytes.size)
                    throw mapGuestThrowable(e)
                }
                val guestCallNanos = System.nanoTime() - callStartNanos
                state.noteMemory(memory)

                bestEffortFree(free, methodPtr, methodBytes.size)
                bestEffortFree(free, paramsPtr, paramsBytes.size)

                if (result == null || result.isEmpty()) {
                    throw PluginCallException(
                        PluginFailureKind.ABI_VIOLATION,
                        "插件 tuneunseal_call 未返回结果指针",
                    )
                }
                val retPtr = result[0].toInt()
                if (retPtr <= 0) {
                    throw PluginCallException(
                        PluginFailureKind.ABI_VIOLATION,
                        "插件未返回结果（tuneunseal_call 返回空指针）",
                    )
                }

                val memBytes = memoryBytes(memory)
                val headerPtr = retPtr.toLong()
                if (headerPtr + 4L > memBytes) {
                    throw PluginCallException(PluginFailureKind.ABI_VIOLATION, "插件返回结果指针越界")
                }
                val header = memory.readBytes(retPtr, 4)
                val len = readU32Le(header, 0)
                if (len > limits.maxResultBytes.toLong()) {
                    throw PluginCallException(
                        PluginFailureKind.ABI_VIOLATION,
                        "插件返回结果超过大小上限（${limits.maxResultBytes} 字节）",
                    )
                }
                val end = headerPtr + 4L + len
                if (end > memBytes || end > Int.MAX_VALUE.toLong()) {
                    throw PluginCallException(PluginFailureKind.ABI_VIOLATION, "插件返回结果长度越界")
                }
                val lenInt = len.toInt()
                val out = if (lenInt == 0) ByteArray(0) else memory.readBytes(retPtr + 4, lenInt)
                state.noteMemory(memory)
                bestEffortFree(free, retPtr, 4 + lenInt)

                val raw = decodeUtf8Strict(out, "插件返回结果", PluginFailureKind.ENVELOPE_INVALID)
                val totalNanos = System.nanoTime() - callStart
                return parseEnvelope(
                    raw = raw,
                    logs = state.logsSnapshot(),
                    stats = PluginCallStats(
                        totalNanos = totalNanos,
                        instanceBuildNanos = instanceBuildNanos,
                        guestCallNanos = guestCallNanos,
                        peakMemoryPages = state.peakMemoryPages,
                        httpRequestCount = state.httpRequestCount,
                        hostCallCount = state.hostCallCount,
                    ),
                )
            } finally {
                wasi.close()
            }
        }
    }

    private fun applyHostMemory(builder: Instance.Builder) {
        enforcedMemoryLimits?.let { builder.withMemoryLimits(it) }
    }

    private fun exportFunction(instance: Instance, name: String): ExportFunction =
        try {
            instance.export(name)
        } catch (e: Throwable) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "插件缺少必需的导出或签名不匹配：$name",
                e,
            )
        }

    private fun guestAlloc(alloc: ExportFunction, memory: Memory, len: Int, what: String): Int {
        val result = try {
            alloc.apply(len.toLong())
        } catch (e: Throwable) {
            throw mapGuestThrowable(e)
        }
        if (result == null || result.isEmpty()) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "插件 alloc 未返回指针（$what）",
            )
        }
        val ptr = result[0].toInt()
        if (ptr <= 0) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "插件内存分配失败（$what，alloc 返回空指针）",
            )
        }
        val memBytes = memoryBytes(memory)
        if (ptr.toLong() + len.toLong() > memBytes) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "插件内存分配越界（$what：ptr=$ptr len=$len，内存 $memBytes 字节）",
            )
        }
        return ptr
    }

    private fun bestEffortFree(free: ExportFunction, ptr: Int, len: Int) {
        if (len <= 0) return
        try {
            free.apply(ptr.toLong(), len.toLong())
        } catch (_: Throwable) {
            // Mirrors desktop `let _ = free.call(...)`: the instance is dropped
            // right after this call, so cleanup failures cannot affect later calls.
        }
    }

    private fun buildImportValues(wasi: WasiPreview1, state: InvocationHostState): ImportValues =
        ImportValues.builder()
            .addFunction(*wasi.toHostFunctions())
            .addFunction(*buildHostFunctions(state))
            .build()

    private fun buildHostFunctions(state: InvocationHostState): Array<HostFunction> = arrayOf(
        hostFunction("http_request", 2, returnsI32 = true) { instance, args ->
            handleHttpRequest(instance, args, state)
        },
        hostFunction("log", 3, returnsI32 = false) { instance, args ->
            handleLog(instance, args, state)
            0L
        },
        hostFunction("config_get", 2, returnsI32 = true) { instance, args ->
            handleConfigGet(instance, args, state)
        },
        hostFunction("secret_get", 2, returnsI32 = true) { instance, args ->
            handleSecretGet(instance, args, state)
        },
        hostFunction("file_request", 2, returnsI32 = true) { instance, args ->
            handleFileRequest(instance, args, state)
        },
    )

    private fun hostFunction(
        name: String,
        paramCount: Int,
        returnsI32: Boolean,
        body: (Instance, LongArray) -> Long,
    ): HostFunction {
        val params = List(paramCount) { ValueType.I32 }
        val returns = if (returnsI32) listOf(ValueType.I32) else emptyList()
        return HostFunction(
            "tuneunseal",
            name,
            params,
            returns,
            object : WasmFunctionHandle {
                override fun apply(instance: Instance, vararg args: Long): LongArray {
                    val value = body(instance, args)
                    return if (returnsI32) longArrayOf(value) else longArrayOf()
                }
            },
        )
    }

    private fun handleHttpRequest(instance: Instance, args: LongArray, state: InvocationHostState): Long {
        state.hostCallCount++
        state.httpRequestCount++
        val bytes = readGuestBytes(
            instance,
            "http_request",
            args,
            ptrIndex = 0,
            lenIndex = 1,
            maxLen = limits.maxHttpRequestJsonBytes,
        )
        val requestJson = decodeUtf8Strict(bytes, "http_request 请求", PluginFailureKind.ABI_VIOLATION)
        val envelope = try {
            state.ports.http.request(requestJson)
        } catch (e: Exception) {
            throw PluginCallException(
                PluginFailureKind.INTERNAL,
                "宿主 http_request 处理失败：${detail(e)}",
                e,
            )
        }
        return writeGuestResult(instance, envelope.toByteArray(Charsets.UTF_8), state)
    }

    private fun handleLog(instance: Instance, args: LongArray, state: InvocationHostState) {
        state.hostCallCount++
        val level = args[0].toInt()
        val levelName = when (level) {
            0 -> "debug"
            1 -> "info"
            2 -> "warn"
            3 -> "error"
            else -> "log"
        }
        val prefix = "[$levelName] "
        val ptrLong = args[1]
        val lenLong = args[2]
        // `log` is best-effort telemetry: invalid buffers and oversized messages
        // never fail the plugin call; they are dropped or truncated with a marker.
        if (ptrLong < 0 || lenLong < 0) {
            state.addLog(prefix + LOG_LINE_TRUNCATION_MARKER)
            return
        }
        val maxMessageBytes = limits.maxLogMessageBytes
        var truncated = lenLong > maxMessageBytes.toLong()
        val toRead = minOf(lenLong, maxMessageBytes.toLong())
        val raw: ByteArray = try {
            val memory = instance.memory()
            val memBytes = memoryBytes(memory)
            when {
                ptrLong >= memBytes -> {
                    state.addLog(prefix + LOG_LINE_TRUNCATION_MARKER)
                    return
                }
                ptrLong + toRead > memBytes -> {
                    truncated = true
                    val available = (memBytes - ptrLong).coerceAtMost(maxMessageBytes.toLong()).toInt()
                    if (available <= 0) ByteArray(0) else memory.readBytes(ptrLong.toInt(), available)
                }
                toRead <= 0L -> ByteArray(0)
                else -> memory.readBytes(ptrLong.toInt(), toRead.toInt())
            }
        } catch (_: Throwable) {
            state.addLog(prefix + LOG_LINE_TRUNCATION_MARKER)
            return
        }
        // When the guest message was cut at a byte cap, drop an incomplete
        // trailing UTF-8 sequence instead of decoding it as U+FFFD.
        val decodeBytes = if (truncated) raw.copyOf(trimTrailingIncompleteUtf8(raw)) else raw
        val text = String(decodeBytes, Charsets.UTF_8)
        state.addLog(truncateLogLine(prefix + text, maxMessageBytes, truncated))
    }

    /** Length of the longest prefix of [bytes] that does not end in an incomplete UTF-8 sequence. */
    private fun trimTrailingIncompleteUtf8(bytes: ByteArray): Int {
        var i = bytes.size - 1
        var continuations = 0
        while (i >= 0 && continuations < 3 && (bytes[i].toInt() and 0xC0) == 0x80) {
            i--
            continuations++
        }
        if (i < 0) return bytes.size
        val lead = bytes[i].toInt() and 0xFF
        val expected = when {
            lead < 0x80 -> 1
            lead in 0xC2..0xDF -> 2
            lead in 0xE0..0xEF -> 3
            lead in 0xF0..0xF4 -> 4
            else -> return bytes.size
        }
        val available = bytes.size - i
        return if (available < expected) i else bytes.size
    }

    /** UTF-8-safe line truncation: the stored line never exceeds [maxBytes] UTF-8 bytes. */
    private fun truncateLogLine(line: String, maxBytes: Int, forceMarker: Boolean): String {
        if (!forceMarker && line.toByteArray(Charsets.UTF_8).size <= maxBytes) return line
        val marker = LOG_LINE_TRUNCATION_MARKER
        val markerBytes = marker.toByteArray(Charsets.UTF_8).size
        val budget = maxBytes - markerBytes
        if (budget < 0) {
            // Pathologically small configured limit: keep a valid UTF-8 prefix only.
            return truncateUtf8(line, maxBytes)
        }
        return truncateUtf8(line, budget) + marker
    }

    private fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val bytes = when {
                cp <= 0x7f -> 1
                cp <= 0x7ff -> 2
                cp <= 0xffff -> 3
                else -> 4
            }
            if (used + bytes > maxBytes) break
            out.appendCodePoint(cp)
            used += bytes
            i += charCount
        }
        return out.toString()
    }

    private fun handleConfigGet(instance: Instance, args: LongArray, state: InvocationHostState): Long {
        state.hostCallCount++
        // Ignore pointer/length per spec; still bound the guest args shape.
        val envelope = try {
            state.ports.config.get()
        } catch (e: Exception) {
            throw PluginCallException(
                PluginFailureKind.INTERNAL,
                "宿主 config_get 处理失败：${detail(e)}",
                e,
            )
        }
        return writeGuestResult(instance, envelope.toByteArray(Charsets.UTF_8), state)
    }

    private fun handleSecretGet(instance: Instance, args: LongArray, state: InvocationHostState): Long {
        state.hostCallCount++
        val bytes = readGuestBytes(
            instance,
            "secret_get",
            args,
            ptrIndex = 0,
            lenIndex = 1,
            maxLen = limits.maxSecretRequestJsonBytes,
        )
        val requestJson = decodeUtf8Strict(bytes, "secret_get 请求", PluginFailureKind.ABI_VIOLATION)
        val envelope = try {
            state.ports.secret.get(requestJson)
        } catch (e: Exception) {
            throw PluginCallException(
                PluginFailureKind.INTERNAL,
                "宿主 secret_get 处理失败：${detail(e)}",
                e,
            )
        }
        return writeGuestResult(instance, envelope.toByteArray(Charsets.UTF_8), state)
    }

    private fun handleFileRequest(instance: Instance, args: LongArray, state: InvocationHostState): Long {
        state.hostCallCount++
        val bytes = readGuestBytes(
            instance,
            "file_request",
            args,
            ptrIndex = 0,
            lenIndex = 1,
            maxLen = limits.maxFileRequestJsonBytes,
        )
        val requestJson = decodeUtf8Strict(bytes, "file_request 请求", PluginFailureKind.ABI_VIOLATION)
        val envelope = try {
            state.ports.file.request(requestJson)
        } catch (e: Exception) {
            throw PluginCallException(
                PluginFailureKind.INTERNAL,
                "宿主 file_request 处理失败：${detail(e)}",
                e,
            )
        }
        return writeGuestResult(instance, envelope.toByteArray(Charsets.UTF_8), state)
    }

    private fun readGuestBytes(
        instance: Instance,
        what: String,
        args: LongArray,
        ptrIndex: Int,
        lenIndex: Int,
        maxLen: Int,
    ): ByteArray {
        val ptrLong = args[ptrIndex]
        val lenLong = args[lenIndex]
        if (ptrLong < 0 || lenLong < 0 || lenLong > maxLen.toLong()) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "$what 指针或长度无效（上限 $maxLen 字节）",
            )
        }
        val memory = instance.memory()
        val ptr = ptrLong.toInt()
        val len = lenLong.toInt()
        val memBytes = memoryBytes(memory)
        if (ptr.toLong() + len.toLong() > memBytes) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "$what 指针越界（ptr=$ptr len=$len，内存 $memBytes 字节）",
            )
        }
        return if (len == 0) ByteArray(0) else memory.readBytes(ptr, len)
    }

    /** Allocates a guest buffer via `alloc`, writes `[u32 LE len][bytes]`, returns the pointer. */
    private fun writeGuestResult(instance: Instance, out: ByteArray, state: InvocationHostState): Long {
        if (out.size > state.limits.maxHostResultBytes || out.size > Int.MAX_VALUE - 4) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "宿主结果超过大小上限（${state.limits.maxHostResultBytes} 字节）",
            )
        }
        val memory = instance.memory()
        val alloc = try {
            instance.export("alloc")
        } catch (e: Throwable) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "插件缺少 alloc 导出，无法回写宿主结果",
                e,
            )
        }
        val total = out.size + 4
        val allocResult = try {
            alloc.apply(total.toLong())
        } catch (e: Throwable) {
            throw mapGuestThrowable(e)
        }
        if (allocResult == null || allocResult.isEmpty()) {
            throw PluginCallException(PluginFailureKind.ABI_VIOLATION, "插件 alloc 未返回指针")
        }
        val ptr = allocResult[0].toInt()
        if (ptr <= 0) {
            throw PluginCallException(
                PluginFailureKind.ABI_VIOLATION,
                "插件内存分配失败（alloc 返回空指针）",
            )
        }
        if (ptr.toLong() + total.toLong() > memoryBytes(memory)) {
            throw PluginCallException(PluginFailureKind.ABI_VIOLATION, "宿主结果回写越界")
        }
        val header = ByteArray(4)
        writeU32Le(header, out.size)
        memory.write(ptr, header, 0, 4)
        if (out.isNotEmpty()) {
            memory.write(ptr + 4, out, 0, out.size)
        }
        state.noteMemory(memory)
        return ptr.toLong()
    }

    private fun parseEnvelope(
        raw: String,
        logs: List<String>,
        stats: PluginCallStats,
    ): PluginCallResponse {
        val root = try {
            Json.parseToJsonElement(raw)
        } catch (e: Exception) {
            throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的结果不是有效 JSON：${detail(e)}",
                e,
            )
        }
        val obj = root as? JsonObject
            ?: throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的结果不是 JSON 对象",
            )
        val okPrimitive = obj["ok"] as? JsonPrimitive
        if (okPrimitive == null || okPrimitive.isString) {
            throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的结果格式无效：缺少布尔字段 ok",
            )
        }
        val ok = okPrimitive.booleanOrNull
            ?: throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的结果格式无效：缺少布尔字段 ok",
            )
        if (ok) {
            val data = obj["data"]
                ?: throw PluginCallException(
                    PluginFailureKind.ENVELOPE_INVALID,
                    "插件返回的成功信封缺少 data 字段",
                )
            return PluginCallResponse(
                ok = true,
                dataJson = data.toString(),
                error = null,
                logs = logs,
                stats = stats,
            )
        }
        val errorObj = obj["error"] as? JsonObject
            ?: throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的错误信封缺少 error 字段",
            )
        val code = (errorObj["code"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (code.isEmpty()) {
            throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的错误信封缺少 code",
            )
        }
        if (code.length > MAX_ERROR_CODE_CHARS) {
            throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的错误 code 过长",
            )
        }
        val message = (errorObj["message"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (message.isEmpty()) {
            throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的错误信封缺少 message",
            )
        }
        if (message.length > MAX_ERROR_MESSAGE_CHARS) {
            throw PluginCallException(
                PluginFailureKind.ENVELOPE_INVALID,
                "插件返回的错误 message 过长",
            )
        }
        return PluginCallResponse(
            ok = false,
            dataJson = null,
            error = PluginError(code, message),
            logs = logs,
            stats = stats,
        )
    }

    private fun mapInstantiateFailure(e: Throwable): PluginCallException {
        if (e is PluginCallException) return e
        return PluginCallException(
            PluginFailureKind.INSTANTIATE_FAILED,
            "插件实例化失败：${detail(e)}",
            e,
        )
    }

    private fun mapGuestThrowable(e: Throwable): PluginCallException {
        if (e is PluginCallException) return e
        return when (e) {
            is ChicoryInterruptedException -> PluginCallException(
                PluginFailureKind.INTERRUPTED,
                "插件调用已中断（thread interrupted）",
                e,
            )
            is TrapException -> PluginCallException(
                PluginFailureKind.TRAP,
                "插件执行异常（plugin trap）：${detail(e)}（线性内存上限 ${limits.memoryLimitMiB} MiB）",
                e,
            )
            is ChicoryException -> PluginCallException(
                PluginFailureKind.TRAP,
                "插件执行异常（plugin trap）：${detail(e)}（线性内存上限 ${limits.memoryLimitMiB} MiB）",
                e,
            )
            else -> PluginCallException(
                PluginFailureKind.TRAP,
                "插件执行异常：${e.javaClass.simpleName}: ${e.message ?: "unknown"}",
                e,
            )
        }
    }

    private fun newWasi(): WasiPreview1 = WasiPreview1.builder()
        .withLogger(NoOpLogger)
        .withOptions(
            WasiOptions.builder()
                .withArguments(emptyList())
                .withStdout(NullOutputStream)
                .withStderr(NullOutputStream)
                .withStdin(NullInputStream)
                .build(),
        )
        .build()

    private class InvocationHostState(
        val limits: PluginRuntimeLimits,
        val ports: PluginHostPorts,
    ) {
        private val logs = ArrayList<String>()
        private var logBytes = 0
        private var logTruncated = false

        var httpRequestCount = 0
        var hostCallCount = 0
        var peakMemoryPages = 0

        fun addLog(line: String) {
            if (logTruncated) return
            val lineBytes = line.toByteArray(Charsets.UTF_8).size
            val markerBytes = LOG_TRUNCATION_MARKER.toByteArray(Charsets.UTF_8).size
            // Reserve one entry and the marker bytes so the final list (including
            // the truncation marker) never exceeds either cap.
            val reserveEntry = if (limits.maxLogEntries >= 1 && limits.maxLogBytes >= markerBytes) 1 else 0
            val reserveBytes = if (reserveEntry == 1) markerBytes else 0
            if (logs.size + 1 + reserveEntry > limits.maxLogEntries ||
                logBytes + lineBytes + reserveBytes > limits.maxLogBytes
            ) {
                logTruncated = true
                if (logs.size + 1 <= limits.maxLogEntries && logBytes + markerBytes <= limits.maxLogBytes) {
                    logs.add(LOG_TRUNCATION_MARKER)
                    logBytes += markerBytes
                }
                return
            }
            logs.add(line)
            logBytes += lineBytes
        }

        fun logsSnapshot(): List<String> = ArrayList(logs)

        fun noteMemory(memory: Memory) {
            val pages = memory.pages()
            if (pages > peakMemoryPages) peakMemoryPages = pages
        }
    }

    private object NoOpLogger : Logger {
        override fun log(level: Logger.Level, msg: String, throwable: Throwable?) = Unit
        override fun isLoggable(level: Logger.Level): Boolean = false
    }

    private object NullOutputStream : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    private object NullInputStream : InputStream() {
        override fun read(): Int = -1
        override fun read(b: ByteArray, off: Int, len: Int): Int = -1
    }

    companion object {
        /** Grace period after interrupting a timed-out worker before giving up on it. */
        const val INTERRUPT_GRACE_MILLIS: Long = 2_000L

        private const val MAX_METHOD_BYTES = 128
        private const val MAX_ERROR_CODE_CHARS = 64
        private const val MAX_ERROR_MESSAGE_CHARS = 500

        internal const val LOG_TRUNCATION_MARKER = "(日志过多，已截断)"
        internal const val LOG_LINE_TRUNCATION_MARKER = "…(已截断)"

        private fun memoryBytes(memory: Memory): Long =
            memory.pages().toLong() * PluginRuntimeLimits.PAGE_SIZE

        private fun readU32Le(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xffL) or
                ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
                ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
                ((bytes[offset + 3].toLong() and 0xffL) shl 24)

        private fun writeU32Le(bytes: ByteArray, value: Int) {
            bytes[0] = (value and 0xff).toByte()
            bytes[1] = ((value ushr 8) and 0xff).toByte()
            bytes[2] = ((value ushr 16) and 0xff).toByte()
            bytes[3] = ((value ushr 24) and 0xff).toByte()
        }

        private fun decodeUtf8Strict(bytes: ByteArray, what: String, kind: PluginFailureKind): String {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) {
                throw PluginCallException(kind, "$what 不是有效的 UTF-8", e)
            }
        }

        private fun detail(e: Throwable): String =
            e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
    }
}
