package com.janeluo.tuneunseal.online

import com.janeluo.tuneunseal.model.clampOnlineLimit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One resolved direct stream with the metadata updated by `resolve`. */
data class ResolvedStream(val url: String, val track: OnlineTrack)

/** Result of a completed online download. */
data class DownloadOutcome(
    /** Final published file name (not a full path; destination-specific). */
    val fileName: String,
    /** Non-fatal cover fetch/embed failure; the audio file is still valid. */
    val coverWarning: String? = null,
    /** Final location for display (filesystem path or content URI). */
    val location: String = "",
)

/**
 * Host-side online search, stream resolution, playback cache and download
 * engine (desktop `online.rs` / `download.rs` parity).
 *
 * All audio/cover transfers run on the host through [GuardedHttpClient] and
 * never inside the plugin HTTP bridge. Plugin calls are bounded by the
 * configured timeouts and isolated per source.
 */
class OnlineService(
    val config: OnlineConfig,
    val gateway: OnlinePluginGateway,
    val httpClient: GuardedHttpClient = GuardedHttpClient(config.userAgent),
) {

    // ------------------------------------------------------------------ search

    /**
     * Run stage A (one coroutine per plugin source, preview events as each
     * source finishes) and stage B (round-robin probe workers with a shared
     * deadline). Events are emitted incrementally through [onEvent].
     */
    suspend fun search(
        options: OnlineSearchOptions,
        onEvent: (OnlineSearchEvent) -> Unit,
    ): OnlineSearchResult {
        val query = OnlineContract.rustTrim(options.query)
        val limit = clampOnlineLimit(options.limit)
        val sources = availableRequestedSources(options.sources)
        if (query.isEmpty() || sources.isEmpty()) {
            val result = OnlineSearchResult()
            onEvent(OnlineSearchEvent.Done(result))
            return result
        }

        val perSource = arrayOfNulls<Result<List<SearchRow>>>(sources.size)
        coroutineScope {
            val channel = Channel<Pair<Int, Result<List<SearchRow>>>>(Channel.UNLIMITED)
            for ((index, sourceId) in sources.withIndex()) {
                launch(Dispatchers.IO) {
                    val outcome = try {
                        Result.success(searchPluginSource(sourceId, query, limit))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    channel.send(index to outcome)
                }
            }
            for (received in 0 until sources.size) {
                val (index, outcome) = channel.receive()
                perSource[index] = outcome
                val sourceId = sources[index]
                outcome.fold(
                    onSuccess = { rows ->
                        onEvent(
                            OnlineSearchEvent.SourceFinished(
                                sourceId = sourceId,
                                rows = rows.map { it.track },
                                error = null,
                            ),
                        )
                    },
                    onFailure = { error ->
                        onEvent(
                            OnlineSearchEvent.SourceFinished(
                                sourceId = sourceId,
                                rows = emptyList(),
                                error = error.message ?: error.javaClass.simpleName,
                            ),
                        )
                    },
                )
            }
        }

        val searchRows = ArrayList<SearchRow>()
        val errors = ArrayList<OnlineSourceError>()
        for ((sourceIndex, outcome) in perSource.withIndex()) {
            val sourceId = sources[sourceIndex]
            when {
                outcome == null -> errors.add(OnlineSourceError(sourceId, "搜索线程异常终止"))
                outcome.isSuccess -> searchRows.addAll(outcome.getOrThrow())
                else -> errors.add(
                    OnlineSourceError(
                        sourceId,
                        outcome.exceptionOrNull()?.message
                            ?: outcome.exceptionOrNull()?.javaClass?.simpleName
                            ?: "未知错误",
                    ),
                )
            }
        }

        // Stage A provisional finalize already ran; probe rows that are not
        // explicitly hidden and are missing size/format.
        val probeIndices = searchRows.indices.filter {
            !searchRows[it].forcedHidden && !searchRows[it].track.hasSize()
        }
        val budgetMs = config.timeouts.probeBudgetMs
        if (probeIndices.isNotEmpty() && budgetMs > 0L) {
            probeRows(searchRows, probeIndices, budgetMs)
        }

        val rows = searchRows.map { row ->
            if (row.forcedHidden) row.track else row.track.finalized()
        }
        val result = OnlineSearchResult(tracks = rows, errors = errors)
        onEvent(OnlineSearchEvent.Done(result))
        return result
    }

    private fun availableRequestedSources(requested: List<String>): List<String> {
        val out = ArrayList<String>()
        for (raw in requested) {
            val id = OnlineContract.rustTrim(raw)
            if (id.isEmpty() || out.any { it == id }) continue
            if (gateway.isAvailable(id)) out.add(id)
        }
        return out
    }

    private suspend fun searchPluginSource(
        sourceId: String,
        query: String,
        limit: Int,
    ): List<SearchRow> {
        if (!gateway.isAvailable(sourceId)) {
            throw OnlinePluginException.Unavailable(sourceId)
        }
        val params = OnlineContract.buildSearchParams(query, limit)
        val response = callPlugin(sourceId, "search", params.toString(), config.timeouts.searchMs)
        val data = pluginCallData(response)
        val pluginTracks = OnlineContract.parseSearchResponseWithPolicy(
            data,
            sourceId,
            limit,
            config.allowPrivateNetwork,
        )
        val rows = ArrayList<SearchRow>(pluginTracks.size)
        for (pluginTrack in pluginTracks) {
            val row = convertPluginTrack(sourceId, pluginTrack)
            // Forced-hidden rows keep the plugin's explicit hidden state and
            // are neither probed nor re-finalized; others finalize provisionally.
            if (!row.forcedHidden) {
                row.track = row.track.finalized()
            }
            rows.add(row)
        }
        return rows
    }

    private fun convertPluginTrack(sourceId: String, pluginTrack: PluginTrack): SearchRow {
        val forcedHidden = !pluginTrack.playable || pluginTrack.hiddenReason != null
        val hiddenReason = if (forcedHidden) hiddenReasonFromPlugin(pluginTrack.hiddenReason) else null
        val format = OnlineContract.asciiLowercase(OnlineContract.rustTrim(pluginTrack.format))
        val track = OnlineTrack(
            sourceId = sourceId,
            id = pluginTrack.id,
            title = pluginTrack.title,
            artist = pluginTrack.artist,
            album = pluginTrack.album,
            durationMs = pluginTrack.durationMs,
            format = format,
            sizeBytes = pluginTrack.sizeBytes,
            coverUrl = pluginTrack.coverUrl,
            streamUrl = pluginTrack.streamUrl,
            playable = !forcedHidden,
            hiddenReason = hiddenReason,
            pluginData = pluginTrack.pluginData,
        )
        return SearchRow(track, forcedHidden)
    }

    private fun hiddenReasonFromPlugin(value: String?): HiddenReason =
        if (value?.trim() == "trial_clip") HiddenReason.TRIAL_CLIP else HiddenReason.NO_LINK

    private suspend fun probeRows(
        rows: MutableList<SearchRow>,
        probeIndices: List<Int>,
        budgetMs: Long,
    ) {
        val deadlineNanos = System.nanoTime() + budgetMs * 1_000_000L
        data class ProbeJob(
            val index: Int,
            val sourceId: String,
            val pluginTrack: PluginTrack,
            val track: OnlineTrack,
        )

        val jobs = probeIndices.map { index ->
            val row = rows[index]
            ProbeJob(
                index = index,
                sourceId = row.track.sourceId,
                pluginTrack = OnlineContract.onlineTrackToPluginTrack(row.track),
                track = row.track,
            )
        }
        if (jobs.isEmpty()) return
        val workerCount = minOf(PROBE_THREADS, jobs.size).coerceAtLeast(1)
        val updates = java.util.Collections.synchronizedList(ArrayList<Pair<Int, OnlineTrack>>())
        coroutineScope {
            for (worker in 0 until workerCount) {
                val workerJobs = jobs.filterIndexed { jobIndex, _ -> jobIndex % workerCount == worker }
                if (workerJobs.isEmpty()) continue
                launch(Dispatchers.IO) {
                    for (job in workerJobs) {
                        val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
                        if (remainingMs <= 0L) break
                        val timeoutMs = minOf(config.timeouts.probeMs, remainingMs)
                        if (timeoutMs <= 0L) break
                        try {
                            val params = OnlineContract.buildResolveParams(job.pluginTrack)
                            val response = callPlugin(job.sourceId, "resolve", params.toString(), timeoutMs)
                            val data = pluginCallData(response)
                            val resolved = OnlineContract.parseResolveResponseWithPolicy(
                                data,
                                config.allowPrivateNetwork,
                            )
                            val updated = applyProbeResult(job.track, resolved, config.allowPrivateNetwork)
                            if (updated != null) updates.add(job.index to updated)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Probe failures are swallowed; row keeps provisional state.
                        }
                    }
                }
            }
        }
        for ((index, track) in updates) {
            if (index in rows.indices) rows[index] = rows[index].copy(track = track)
        }
    }

    private fun applyProbeResult(
        track: OnlineTrack,
        result: ResolveResult,
        allowPrivateNetwork: Boolean,
    ): OnlineTrack? {
        val url = result.streamUrl ?: return null
        try {
            OnlineContract.validateUrl("stream_url", url, allowPrivateNetwork)
        } catch (_: OnlineException) {
            return null
        }
        val size = if (result.sizeBytes != null) {
            if (!stageBSizeOk(result.sizeBytes)) return null
            result.sizeBytes
        } else {
            track.sizeBytes
        }
        val format = result.format
            ?.let { OnlineContract.asciiLowercase(OnlineContract.rustTrim(it)) }
            ?.takeIf { it.isNotEmpty() }
            ?: extFromUrl(url)
            ?: track.format
        return track.copy(
            streamUrl = url,
            sizeBytes = size,
            format = format,
            coverUrl = result.coverUrl ?: track.coverUrl,
        )
    }

    // ------------------------------------------------------------------ resolve

    /**
     * Resolve a playable direct stream URL and the metadata updated by the
     * plugin's `resolve` response (format, size, cover).
     *
     * Missing/disabled plugins never fall back to a previously resolved URL;
     * plugin invocation/parse failures fall back to the existing valid
     * `stream_url` when present.
     */
    suspend fun resolveTrackStream(sourceId: String, track: OnlineTrack): ResolvedStream {
        // Missing/disabled plugins never fall back to a previously resolved
        // URL; the gateway throws Unavailable / MissingCapability before any
        // invocation. Invocation and parse failures fall back below.
        val pluginTrack = OnlineContract.onlineTrackToPluginTrack(track)
        val params = OnlineContract.buildResolveParams(pluginTrack)

        val resolved = try {
            val response = callPlugin(
                sourceId,
                "resolve",
                params.toString(),
                config.timeouts.resolveMs,
            )
            val data = pluginCallData(response)
            OnlineContract.parseResolveResponseWithPolicy(data, config.allowPrivateNetwork)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OnlinePluginException.Unavailable) {
            throw e
        } catch (e: OnlinePluginException.MissingCapability) {
            throw e
        } catch (e: Exception) {
            return fallbackToExistingStream(track, e)
        }

        val url = if (resolved.streamUrl != null) {
            OnlineContract.validateUrl("stream_url", resolved.streamUrl, config.allowPrivateNetwork)
            resolved.streamUrl
        } else {
            existingStreamUrl(track) ?: return fallbackToExistingStream(
                track,
                OnlineException("插件未返回有效的播放地址"),
            )
        }
        var updated = track.copy(streamUrl = url)
        if (resolved.sizeBytes != null) {
            if (!stageBSizeOk(resolved.sizeBytes)) {
                throw OnlineException("解析结果大小无效：${resolved.sizeBytes} 字节")
            }
            updated = updated.copy(sizeBytes = resolved.sizeBytes)
        }
        val format = resolved.format
            ?.let { OnlineContract.asciiLowercase(OnlineContract.rustTrim(it)) }
            ?.takeIf { it.isNotEmpty() }
            ?: extFromUrl(url)
            ?: updated.format
        updated = updated.copy(format = format)
        if (resolved.coverUrl != null) {
            updated = updated.copy(coverUrl = resolved.coverUrl)
        }
        return ResolvedStream(url, updated)
    }

    private fun fallbackToExistingStream(track: OnlineTrack, error: Throwable): ResolvedStream {
        val existing = existingStreamUrl(track)
        if (existing != null) {
            return ResolvedStream(existing, track.copy(streamUrl = existing))
        }
        throw when (error) {
            is OnlineException -> error
            is OnlinePluginException -> error
            else -> OnlineException(error.message ?: error.javaClass.simpleName)
        }
    }

    private fun existingStreamUrl(track: OnlineTrack): String? {
        val url = track.streamUrl?.trim()?.takeIf { it.isNotEmpty() && isValidHttpUrl(it) } ?: return null
        OnlineContract.validateUrl("stream_url", url, config.allowPrivateNetwork)
        return url
    }

    // ------------------------------------------------------------------ cache / play

    /**
     * Download (or reuse cached) audio for an online track into
     * `<cache>/remote/<source_id>/<hash>.<ext>`. The cache key depends only on
     * the source ID and track ID, so replaying the same result never
     * re-downloads. The audio transfer always runs on the host.
     */
    suspend fun acquireOnlineAudio(track: OnlineTrack, cacheDir: File): File {
        try {
            return acquireOnlineAudioInner(track, cacheDir)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            throw OnlineException("获取音频失败：$message")
        }
    }

    private suspend fun acquireOnlineAudioInner(track: OnlineTrack, cacheDir: File): File {
        val sourceId = track.sourceId
        if (!gateway.isAvailable(sourceId)) {
            throw OnlinePluginException.Unavailable(sourceId)
        }
        val dir = File(File(cacheDir, "remote"), sourceId)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw OnlineException("无法创建缓存目录（${dir.path}）：无法创建目录")
        }
        val hash = fnv1a64Hex(sourceId, track.id)
        findCachedFile(dir, hash)?.let { return it }
        val resolved = resolveTrackStream(sourceId, track)
        val link = resolved.url
        var partFile: File? = null
        try {
            httpClient.get(
                link,
                emptyMap(),
                GuardedGetOptions(
                    connectTimeoutMs = config.timeouts.connectMs,
                    totalTimeoutMs = config.timeouts.downloadMs,
                    allowPrivateNetwork = config.allowPrivateNetwork,
                ),
            ).use { response ->
                if (!response.isSuccessful) {
                    throw OnlineException("HTTP ${response.status}")
                }
                val declared = response.contentLength
                if (declared != null && declared > AUDIO_MAX_BYTES) {
                    throw OnlineException("音频超过大小上限（$AUDIO_MAX_BYTES 字节）")
                }
                val ext = guessExtension(link, response.contentType)
                val part = File(dir, "$hash.$ext.part")
                val final = File(dir, "$hash.$ext")
                partFile = part
                part.delete()
                val stream = response.bodyStream() ?: throw OnlineException("读取响应失败：响应为空")
                try {
                    FileOutputStream(part).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = try {
                                stream.read(buffer)
                            } catch (e: IOException) {
                                throw OnlineException("读取响应失败：${e.message ?: e.javaClass.simpleName}")
                            }
                            if (read < 0) break
                            total += read
                            if (total > AUDIO_MAX_BYTES) {
                                throw OnlineException("音频超过大小上限（$AUDIO_MAX_BYTES 字节）")
                            }
                            try {
                                out.write(buffer, 0, read)
                            } catch (e: IOException) {
                                throw OnlineException(e.message ?: e.javaClass.simpleName)
                            }
                        }
                        try {
                            out.flush()
                        } catch (e: IOException) {
                            throw OnlineException(e.message ?: e.javaClass.simpleName)
                        }
                    }
                } finally {
                    try {
                        stream.close()
                    } catch (_: Exception) {
                    }
                }
                if (final.exists()) final.delete()
                if (!part.renameTo(final)) {
                    throw OnlineException("无法写入缓存文件（${final.path}）")
                }
                partFile = null
                val length = final.length()
                if (length < MIN_DOWNLOADED_BYTES) {
                    final.delete()
                    throw OnlineException("音频过短，可能是提示音或试听片段")
                }
                return final
            }
        } finally {
            try {
                partFile?.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun findCachedFile(dir: File, hash: String): File? {
        val prefix = "$hash."
        val entries = dir.listFiles() ?: return null
        return entries.firstOrNull { file ->
            file.isFile && file.name.startsWith(prefix) && !file.name.endsWith(".part")
        }
    }

    private fun guessExtension(url: String, contentType: String?): String {
        val known = setOf("mp3", "flac", "ogg", "oga", "wav", "m4a", "mp4", "aac", "aiff", "aif")
        val parsed = url.trim().toHttpUrlOrNull()
        val path = parsed?.encodedPath?.lowercase(Locale.ROOT) ?: ""
        val ext = path.substringAfterLast('.', "")
        if (ext in known) {
            return if (ext == "oga") "ogg" else ext
        }
        if (contentType != null) {
            val ct = OnlineContract.asciiLowercase(contentType)
            if (ct.contains("mpeg") || ct.contains("mp3")) return "mp3"
            if (ct.contains("flac")) return "flac"
            if (ct.contains("ogg")) return "ogg"
            if (ct.contains("wav")) return "wav"
            if (ct.contains("mp4") || ct.contains("m4a")) return "m4a"
            if (ct.contains("aac")) return "aac"
            if (ct.contains("aiff")) return "aiff"
        }
        return "mp3"
    }

    // ------------------------------------------------------------------ download

    /**
     * Download a playable online track into [directory] with full validation,
     * best-effort cover embedding and no-overwrite publication.
     */
    suspend fun downloadOnlineTrack(
        track: OnlineTrack,
        directory: DownloadDirectory,
    ): DownloadOutcome {
        try {
            return downloadOnlineTrackInner(track, directory)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = e.message ?: e.javaClass.simpleName
            throw OnlineException("下载失败：$message")
        }
    }

    private suspend fun downloadOnlineTrackInner(
        track: OnlineTrack,
        directory: DownloadDirectory,
    ): DownloadOutcome {
        val sourceId = track.sourceId
        if (!gateway.isAvailable(sourceId)) {
            throw OnlinePluginException.Unavailable(sourceId)
        }
        if (!track.playable) {
            throw OnlineException("该歌曲不可下载：未找到完整直链或仅试听片段")
        }
        directory.ensureReady()
        val resolved = resolveTrackStream(sourceId, track)
        val link = resolved.url
        var tempFile: File? = null
        try {
            httpClient.get(
                link,
                emptyMap(),
                GuardedGetOptions(
                    connectTimeoutMs = config.timeouts.connectMs,
                    totalTimeoutMs = config.timeouts.downloadMs,
                    allowPrivateNetwork = config.allowPrivateNetwork,
                ),
            ).use { response ->
                if (!response.isSuccessful) {
                    throw OnlineException("HTTP ${response.status}")
                }
                val declared = response.contentLength
                if (declared != null && declared > AUDIO_MAX_BYTES) {
                    throw OnlineException("音频超过大小上限（$AUDIO_MAX_BYTES 字节）")
                }
                val contentType = response.contentType
                if (contentType != null && isNonAudioContentType(contentType)) {
                    val mime = contentType.substringBefore(';').trim()
                    throw OnlineException("服务器返回的不是音频（Content-Type: $mime）")
                }
                val finalUrl = response.finalUrl.toString()
                val ext = resolveDownloadExtension(
                    finalUrl,
                    link,
                    contentType,
                    resolved.track.format,
                ) ?: throw OnlineException("无法确定音频格式扩展名")
                val stem = sanitizeFileStem(track.title, track.artist, sourceId, track.id)
                val temp = directory.createTempFile()
                tempFile = temp
                var total = 0L
                val stream = response.bodyStream()
                try {
                    FileOutputStream(temp).use { out ->
                        if (stream != null) {
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = try {
                                    stream.read(buffer)
                                } catch (e: IOException) {
                                    throw OnlineException("读取响应失败：${e.message ?: e.javaClass.simpleName}")
                                }
                                if (read < 0) break
                                total += read
                                if (total > AUDIO_MAX_BYTES) {
                                    throw OnlineException("音频超过大小上限（$AUDIO_MAX_BYTES 字节）")
                                }
                                try {
                                    out.write(buffer, 0, read)
                                } catch (e: IOException) {
                                    throw OnlineException(
                                        "写入下载文件失败（${directory.displayName}）：${e.message ?: e.javaClass.simpleName}",
                                    )
                                }
                            }
                        }
                        try {
                            out.flush()
                        } catch (e: IOException) {
                            throw OnlineException(
                                "写入下载文件失败（${directory.displayName}）：${e.message ?: e.javaClass.simpleName}",
                            )
                        }
                    }
                } finally {
                    try {
                        stream?.close()
                    } catch (_: Exception) {
                    }
                }
                if (declared != null && total != declared) {
                    throw OnlineException("文件不完整（已接收 $total 字节，应为 $declared 字节）")
                }
                if (total < MIN_DOWNLOADED_BYTES) {
                    throw OnlineException("音频过短，可能是提示音或试听片段")
                }
                // Cover fetching/embedding is best-effort: any failure leaves the
                // fully downloaded `.part` bytes untouched and still publishes audio.
                var coverWarning: String? = null
                val coverUrl = resolved.track.coverUrl?.trim()?.takeIf { it.isNotEmpty() }
                if (coverUrl != null) {
                    try {
                        val cover = fetchCover(
                            url = coverUrl,
                            connectTimeoutMs = minOf(config.timeouts.connectMs, COVER_CONNECT_TIMEOUT_MS),
                            totalTimeoutMs = minOf(config.timeouts.audioProbeMs, COVER_TOTAL_TIMEOUT_MS),
                            allowPrivateNetwork = config.allowPrivateNetwork,
                            httpClient = httpClient,
                        )
                        embedCoverInFile(temp, ext, cover)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        coverWarning = e.message ?: e.javaClass.simpleName
                    }
                }
                val published = directory.publish(temp, stem, ext)
                tempFile = null
                return DownloadOutcome(
                    fileName = published.fileName,
                    coverWarning = coverWarning,
                    location = published.location,
                )
            }
        } finally {
            tempFile?.let { directory.cleanupTemp(it) }
        }
    }

    // ------------------------------------------------------------------ helpers

    private suspend fun callPlugin(
        sourceId: String,
        method: String,
        paramsJson: String,
        timeoutMs: Long,
    ): PluginInvocationResponse {
        val effective = timeoutMs.coerceAtLeast(1L)
        val response = withTimeoutOrNull(effective) {
            runInterruptible(Dispatchers.IO) {
                gateway.call(sourceId, method, paramsJson, effective)
            }
        }
        return response ?: throw OnlineException("插件调用超时（$effective 毫秒）")
    }

    private fun pluginCallData(response: PluginInvocationResponse): JsonElement {
        if (response.ok) {
            val data = response.dataJson ?: return JsonNull
            return try {
                Json.parseToJsonElement(data)
            } catch (e: Exception) {
                throw OnlineException("插件返回数据无效：${e.message ?: e.javaClass.simpleName}")
            }
        }
        val code = response.errorCode ?: "unknown"
        val message = response.errorMessage ?: "未知错误"
        throw OnlineException("插件调用失败：$message（$code）")
    }
}

private data class SearchRow(var track: OnlineTrack, val forcedHidden: Boolean)

/** `stage_b_size_ok`: plausible full-track sizes accepted from probe/resolve. */
internal fun stageBSizeOk(size: Long): Boolean =
    size >= MIN_AUDIO_BYTES && size <= AUDIO_MAX_BYTES && size != 252_992L && size != 208_879L
