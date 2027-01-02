package com.janeluo.tuneunseal.online

import com.janeluo.tuneunseal.library.TagReader
import java.io.File
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OnlineServiceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun service(gateway: OnlinePluginGateway, config: OnlineConfig = testConfig()): OnlineService =
        OnlineService(config, gateway, GuardedHttpClient(config.userAgent))

    private fun trackJson(
        id: String,
        title: String = "曲目",
        artist: String = "歌手",
        album: String = "专辑",
        durationMs: Long = 200_000L,
        format: String = "mp3",
        sizeBytes: Long = 4_000_000L,
        extra: (JsonObjectBuilder.() -> Unit)? = null,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("duration_ms", durationMs)
        put("format", format)
        put("size_bytes", sizeBytes)
        extra?.invoke(this)
    }

    private fun searchResponse(vararg tracks: JsonObject): PluginInvocationResponse =
        okResponse(
            buildJsonObject {
                putJsonArray("tracks") { tracks.forEach { add(it) } }
            },
        )

    private fun resolveOk(
        streamUrl: String? = null,
        format: String? = null,
        sizeBytes: Long? = null,
        coverUrl: String? = null,
    ): PluginInvocationResponse = okResponse(
        buildJsonObject {
            streamUrl?.let { put("stream_url", it) }
            format?.let { put("format", it) }
            sizeBytes?.let { put("size_bytes", it) }
            coverUrl?.let { put("cover_url", it) }
        },
    )

    private fun expectError(contains: String, block: () -> Unit) {
        try {
            block()
            fail("expected exception containing '$contains'")
        } catch (e: Exception) {
            assertTrue(
                "message '${e.message}' (${e.javaClass.simpleName}) should contain '$contains'",
                e.message?.contains(contains) == true,
            )
        }
    }

    private fun largeFlac(title: String = "合成曲目", artist: String = "示例歌手"): ByteArray =
        syntheticFlac(title, artist) + ByteArray(40_000)

    private fun audioResponse(bytes: ByteArray, contentType: String = "audio/mpeg"): MockResponse =
        MockResponse().setResponseCode(200)
            .addHeader("Content-Type", contentType)
            .setBody(okio.Buffer().write(bytes))

    private fun audioFiles(dir: File): List<String> =
        dir.listFiles()?.map { it.name }?.sorted() ?: emptyList()

    // ------------------------------------------------------------------ search

    @Test
    fun `search aggregates sources in order emits incremental events and probes missing sizes`() = runBlocking {
        val gateway = FakeGateway(setOf("alpha", "beta"))
        gateway.handler = { call ->
            when {
                call.method == "search" && call.sourceId == "alpha" -> searchResponse(
                    trackJson("a1"),
                    trackJson(
                        "a2",
                        format = "mp3",
                        sizeBytes = 0,
                        extra = {
                            put("plugin_data", buildJsonObject { put("k", "v") })
                        },
                    ),
                )
                call.method == "search" && call.sourceId == "beta" -> searchResponse(
                    trackJson(
                        "b1",
                        extra = {
                            put("playable", false)
                            put("hidden_reason", "trial_clip")
                        },
                    ),
                    trackJson("b2", format = "mp3", sizeBytes = 0),
                )
                call.method == "resolve" -> when (resolveTrackId(call.paramsJson)) {
                    "a2" -> resolveOk(
                        streamUrl = server.url("/audio/a2.flac").toString(),
                        format = "flac",
                        sizeBytes = 5_000_000L,
                        coverUrl = server.url("/cover.jpg").toString(),
                    )
                    // Invalid stage-B size (desktop sentinel) is rejected, row stays provisional.
                    "b2" -> resolveOk(
                        streamUrl = server.url("/audio/b2.mp3").toString(),
                        sizeBytes = 252_992L,
                    )
                    else -> error("unexpected resolve for ${call.paramsJson}")
                }
                else -> error("unexpected call $call")
            }
        }
        val events = ArrayList<OnlineSearchEvent>()
        val result = service(gateway).search(
            OnlineSearchOptions(sources = listOf("alpha", "beta", "alpha", "unknown"), query = " 周杰伦 ", limit = 99),
            onEvent = { events.add(it) },
        )

        // Requested sources are trimmed, deduplicated, filtered by availability and kept in order.
        val searchCalls = gateway.calls.filter { it.method == "search" }
        assertEquals(2, searchCalls.size)
        assertEquals(setOf("alpha", "beta"), searchCalls.map { it.sourceId }.toSet())
        for (call in searchCalls) {
            assertEquals("周杰伦", searchQuery(call.paramsJson))
            assertEquals(50, searchLimit(call.paramsJson))
            assertEquals(2_000L, call.timeoutMs)
        }
        // Forced-hidden rows and rows with a size are never probed.
        val resolveCalls = gateway.calls.filter { it.method == "resolve" }
        assertEquals(setOf("a2", "b2"), resolveCalls.map { resolveTrackId(it.paramsJson) }.toSet())
        val a2Resolve = resolveCalls.first { resolveTrackId(it.paramsJson) == "a2" }
        val pluginData = resolveTrackObject(a2Resolve.paramsJson)["plugin_data"]!!.jsonObject
        assertEquals("v", pluginData["k"]!!.jsonPrimitive.content)

        // Events: one SourceFinished per source carrying provisional rows, then Done.
        assertEquals(3, events.size)
        assertTrue(events.last() is OnlineSearchEvent.Done)
        val finished = events.filterIsInstance<OnlineSearchEvent.SourceFinished>()
        assertEquals(setOf("alpha", "beta"), finished.map { it.sourceId }.toSet())
        val alphaFinished = finished.first { it.sourceId == "alpha" }
        assertNull(alphaFinished.error)
        assertEquals(2, alphaFinished.rows.size)
        assertFalse("a2 is provisionally hidden until probed", alphaFinished.rows[1].playable)
        assertEquals(HiddenReason.NO_LINK, alphaFinished.rows[1].hiddenReason)
        val betaFinished = finished.first { it.sourceId == "beta" }
        assertEquals(HiddenReason.TRIAL_CLIP, betaFinished.rows[0].hiddenReason)
        assertFalse(betaFinished.rows[0].playable)

        // Final result preserves source order: alpha rows then beta rows.
        assertTrue(result.errors.isEmpty())
        assertEquals(listOf("a1", "a2", "b1", "b2"), result.tracks.map { it.id })
        val a1 = result.tracks[0]
        assertTrue(a1.playable)
        assertNull(a1.hiddenReason)
        val a2 = result.tracks[1]
        assertTrue(a2.playable)
        assertNull(a2.hiddenReason)
        assertEquals("flac", a2.format)
        assertEquals(5_000_000L, a2.sizeBytes)
        assertEquals(server.url("/audio/a2.flac").toString(), a2.streamUrl)
        assertEquals(server.url("/cover.jpg").toString(), a2.coverUrl)
        assertEquals("v", a2.pluginData!!.jsonObject["k"]!!.jsonPrimitive.content)
        val b1 = result.tracks[2]
        assertFalse(b1.playable)
        assertEquals(HiddenReason.TRIAL_CLIP, b1.hiddenReason)
        val b2 = result.tracks[3]
        assertFalse(b2.playable)
        assertEquals(HiddenReason.NO_LINK, b2.hiddenReason)
        assertNull(b2.streamUrl)
    }

    @Test
    fun `search isolates per-source failures and reports errors in requested order`() = runBlocking {
        val gateway = FakeGateway(setOf("good", "bad1", "bad2"))
        gateway.handler = { call ->
            when (call.sourceId) {
                "good" -> searchResponse(trackJson("g1"))
                "bad1" -> throw OnlinePluginException.InvocationFailed("插件调用失败：boom")
                else -> errorResponse("E1", "坏了")
            }
        }
        val events = ArrayList<OnlineSearchEvent>()
        val result = service(gateway).search(
            OnlineSearchOptions(sources = listOf("good", "bad1", "bad2"), query = "q", limit = 20),
            onEvent = { events.add(it) },
        )
        assertEquals(listOf("g1"), result.tracks.map { it.id })
        assertEquals(
            listOf(
                OnlineSourceError("bad1", "插件调用失败：boom"),
                OnlineSourceError("bad2", "插件调用失败：坏了（E1）"),
            ),
            result.errors,
        )
        val finished = events.filterIsInstance<OnlineSearchEvent.SourceFinished>()
        assertEquals(3, finished.size)
        val bad1 = finished.first { it.sourceId == "bad1" }
        assertEquals(emptyList<OnlineTrack>(), bad1.rows)
        assertEquals("插件调用失败：boom", bad1.error)
        val bad2 = finished.first { it.sourceId == "bad2" }
        assertEquals("插件调用失败：坏了（E1）", bad2.error)
        val done = events.last() as OnlineSearchEvent.Done
        assertEquals(result, done.result)
    }

    @Test
    fun `search returns empty result when all sources fail`() = runBlocking {
        val gateway = FakeGateway(setOf("bad1", "bad2"))
        gateway.handler = { call ->
            if (call.sourceId == "bad1") {
                throw OnlinePluginException.InvocationFailed("插件调用失败：boom")
            }
            errorResponse("E1", "坏了")
        }
        val events = ArrayList<OnlineSearchEvent>()
        val result = service(gateway).search(
            OnlineSearchOptions(sources = listOf("bad1", "bad2"), query = "q", limit = 20),
            onEvent = { events.add(it) },
        )
        assertTrue(result.tracks.isEmpty())
        assertEquals(2, result.errors.size)
        assertTrue(events.last() is OnlineSearchEvent.Done)
    }

    @Test
    fun `search skips unavailable sources and short-circuits empty query or empty selection`() = runBlocking {
        val gateway = FakeGateway(setOf("good"))
        gateway.handler = { searchResponse(trackJson("g1")) }
        val service = service(gateway)

        val onlyMissing = service.search(
            OnlineSearchOptions(sources = listOf("missing"), query = "q", limit = 20),
            onEvent = {},
        )
        assertTrue(onlyMissing.tracks.isEmpty())
        assertTrue(onlyMissing.errors.isEmpty())
        assertTrue(gateway.calls.isEmpty())

        val blankQuery = service.search(
            OnlineSearchOptions(sources = listOf("good"), query = "   ", limit = 20),
            onEvent = {},
        )
        assertTrue(blankQuery.tracks.isEmpty())
        assertTrue(gateway.calls.isEmpty())

        val emptySources = service.search(
            OnlineSearchOptions(sources = emptyList(), query = "q", limit = 20),
            onEvent = {},
        )
        assertTrue(emptySources.tracks.isEmpty())
        assertTrue(gateway.calls.isEmpty())

        val mixed = service.search(
            OnlineSearchOptions(sources = listOf("missing", "good"), query = "q", limit = 20),
            onEvent = {},
        )
        assertEquals(listOf("g1"), mixed.tracks.map { it.id })
        assertTrue(mixed.errors.isEmpty())
        assertEquals(listOf("good"), gateway.calls.map { it.sourceId })
    }

    @Test
    fun `search stage a finalizes rows and maps plugin hidden reasons`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { call ->
            when {
                call.method == "search" -> searchResponse(
                    trackJson("ok"),
                    trackJson("small", durationMs = 200_000L, sizeBytes = 100_000L),
                    trackJson("huge", sizeBytes = AUDIO_MAX_BYTES + 1),
                    trackJson(
                        "forcedNoLink",
                        extra = {
                            put("playable", false)
                            put("hidden_reason", "no_link")
                        },
                    ),
                    trackJson(
                        "forcedTrial",
                        extra = {
                            put("playable", false)
                            put("hidden_reason", "trial_clip")
                        },
                    ),
                    trackJson(
                        "forcedByReason",
                        extra = { put("hidden_reason", "weird") },
                    ),
                    trackJson(
                        "probeMe",
                        format = "mp3",
                        sizeBytes = 0,
                        extra = { put("plugin_data", buildJsonObject { put("p", "1") }) },
                    ),
                    trackJson(
                        "probeCover",
                        format = "mp3",
                        sizeBytes = 0,
                        extra = { put("cover_url", server.url("/old.jpg").toString()) },
                    ),
                )
                call.method == "resolve" -> when (resolveTrackId(call.paramsJson)) {
                    "probeMe" -> resolveOk(
                        streamUrl = server.url("/p.m4a").toString(),
                        format = "M4A",
                    )
                    "probeCover" -> resolveOk(
                        streamUrl = server.url("/p2.flac").toString(),
                        sizeBytes = 5_000_000L,
                        coverUrl = server.url("/new.jpg").toString(),
                    )
                    else -> error("unexpected probe ${call.paramsJson}")
                }
                else -> error("unexpected call")
            }
        }
        val result = service(gateway).search(
            OnlineSearchOptions(sources = listOf("com.example.source"), query = "q", limit = 20),
            onEvent = {},
        )
        val byId = result.tracks.associateBy { it.id }
        assertEquals(listOf("ok", "small", "huge", "forcedNoLink", "forcedTrial", "forcedByReason", "probeMe", "probeCover"), result.tracks.map { it.id })

        assertTrue(byId["ok"]!!.playable)
        assertEquals(HiddenReason.TRIAL_CLIP, byId["small"]!!.hiddenReason)
        assertFalse(byId["small"]!!.playable)
        assertEquals(HiddenReason.NO_LINK, byId["huge"]!!.hiddenReason)
        assertEquals(HiddenReason.NO_LINK, byId["forcedNoLink"]!!.hiddenReason)
        assertEquals(HiddenReason.TRIAL_CLIP, byId["forcedTrial"]!!.hiddenReason)
        assertFalse(byId["forcedByReason"]!!.playable)
        assertEquals(HiddenReason.NO_LINK, byId["forcedByReason"]!!.hiddenReason)

        // Probe without a size keeps the row unplayable but records lowercased format and stream URL.
        val probeMe = byId["probeMe"]!!
        assertFalse(probeMe.playable)
        assertEquals(HiddenReason.NO_LINK, probeMe.hiddenReason)
        assertEquals("m4a", probeMe.format)
        assertEquals(0L, probeMe.sizeBytes)
        assertEquals(server.url("/p.m4a").toString(), probeMe.streamUrl)

        // Probe with a valid size, URL-derived format and new cover becomes playable.
        val probeCover = byId["probeCover"]!!
        assertTrue(probeCover.playable)
        assertNull(probeCover.hiddenReason)
        assertEquals("flac", probeCover.format)
        assertEquals(5_000_000L, probeCover.sizeBytes)
        assertEquals(server.url("/new.jpg").toString(), probeCover.coverUrl)
        assertEquals(server.url("/p2.flac").toString(), probeCover.streamUrl)

        val probedIds = gateway.calls.filter { it.method == "resolve" }.map { resolveTrackId(it.paramsJson) }
        assertEquals(setOf("probeMe", "probeCover"), probedIds.toSet())
    }

    @Test
    fun `search probe budget bounds total waiting time and keeps provisional rows`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { call ->
            when (call.method) {
                "search" -> searchResponse(
                    trackJson("slow", format = "mp3", sizeBytes = 0),
                    trackJson("fast"),
                )
                "resolve" -> {
                    Thread.sleep(3_000)
                    resolveOk(streamUrl = server.url("/slow.mp3").toString(), sizeBytes = 5_000_000L)
                }
                else -> error("unexpected call")
            }
        }
        val service = service(gateway, testConfig(probeMs = 400, probeBudgetMs = 150))
        var result: OnlineSearchResult? = null
        val elapsed = measureTimeMillis {
            result = service.search(
                OnlineSearchOptions(sources = listOf("com.example.source"), query = "q", limit = 20),
                onEvent = {},
            )
        }
        assertTrue("search should respect probe budget, took ${elapsed}ms", elapsed < 2_500)
        val slow = result!!.tracks.first { it.id == "slow" }
        assertFalse(slow.playable)
        assertEquals(HiddenReason.NO_LINK, slow.hiddenReason)
        assertTrue(result!!.tracks.first { it.id == "fast" }.playable)
    }

    @Test
    fun `search probe ignores invalid resolve results`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { call ->
            when (call.method) {
                "search" -> searchResponse(trackJson("badSize", format = "mp3", sizeBytes = 0))
                "resolve" -> resolveOk(
                    streamUrl = server.url("/a.mp3").toString(),
                    sizeBytes = 252_992L,
                )
                else -> error("unexpected call")
            }
        }
        val result = service(gateway).search(
            OnlineSearchOptions(sources = listOf("com.example.source"), query = "q", limit = 20),
            onEvent = {},
        )
        val row = result.tracks.single()
        assertFalse(row.playable)
        assertEquals(HiddenReason.NO_LINK, row.hiddenReason)
        assertNull(row.streamUrl)
    }

    // ------------------------------------------------------------------ resolve

    @Test
    fun `resolve returns updated metadata and forwards plugin data`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { call ->
            assertTrue(resolveTrackObject(call.paramsJson).containsKey("plugin_data"))
            resolveOk(
                streamUrl = "https://example.com/a.flac",
                format = "FLAC",
                sizeBytes = 5_000_000L,
                coverUrl = "https://example.com/c.jpg",
            )
        }
        val track = testTrack(
            format = "mp3",
            sizeBytes = 4_000_000L,
            pluginData = buildJsonObject { put("token", "abc") },
        )
        val resolved = service(gateway).resolveTrackStream(track.sourceId, track)
        assertEquals("https://example.com/a.flac", resolved.url)
        assertEquals("flac", resolved.track.format)
        assertEquals(5_000_000L, resolved.track.sizeBytes)
        assertEquals("https://example.com/c.jpg", resolved.track.coverUrl)
        assertEquals("https://example.com/a.flac", resolved.track.streamUrl)
        val params = resolveTrackObject(gateway.calls.single().paramsJson)
        assertEquals("abc", params["plugin_data"]!!.jsonObject["token"]!!.jsonPrimitive.content)
        assertEquals("com.example.source", params["source_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `resolve uses existing stream url when response omits it and derives format from url`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk() }
        val track = testTrack(
            streamUrl = "https://example.com/existing.flac",
            format = "mp3",
            sizeBytes = 4_000_000L,
        )
        val resolved = service(gateway).resolveTrackStream(track.sourceId, track)
        assertEquals("https://example.com/existing.flac", resolved.url)
        assertEquals("flac", resolved.track.format)
        assertEquals(4_000_000L, resolved.track.sizeBytes)

        val noExisting = testTrack(streamUrl = null)
        gateway.handler = { resolveOk() }
        val error = runCatching { service(gateway).resolveTrackStream(noExisting.sourceId, noExisting) }.exceptionOrNull()
        assertTrue(error is OnlineException)
        assertTrue(error!!.message!!.contains("插件未返回有效的播放地址"))
    }

    @Test
    fun `resolve falls back to existing stream url on invocation parse and timeout failures`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        val existingUrl = "https://example.com/old.mp3"

        // Envelope error -> fallback to existing URL.
        gateway.handler = { errorResponse("E", "坏了") }
        val withExisting = testTrack(streamUrl = existingUrl)
        val fallback = service(gateway).resolveTrackStream(withExisting.sourceId, withExisting)
        assertEquals(existingUrl, fallback.url)
        assertEquals(existingUrl, fallback.track.streamUrl)

        // Same error without an existing URL surfaces the plugin error.
        val withoutExisting = testTrack(streamUrl = null)
        expectError("插件调用失败：坏了（E）") {
            runBlocking { service(gateway).resolveTrackStream(withoutExisting.sourceId, withoutExisting) }
        }

        // Invocation failure -> fallback; timeout -> fallback.
        gateway.handler = { throw OnlinePluginException.InvocationFailed("插件调用失败：boom") }
        assertEquals(existingUrl, service(gateway).resolveTrackStream(withExisting.sourceId, withExisting).url)
        expectError("插件调用失败：boom") {
            runBlocking { service(gateway).resolveTrackStream(withoutExisting.sourceId, withoutExisting) }
        }

        gateway.handler = { call ->
            Thread.sleep(1_000)
            resolveOk(streamUrl = "https://example.com/late.mp3")
        }
        val timeoutService = service(gateway, testConfig(resolveMs = 100))
        val timedElapsed = measureTimeMillis {
            val timed = timeoutService.resolveTrackStream(withExisting.sourceId, withExisting)
            assertEquals(existingUrl, timed.url)
        }
        assertTrue("resolve timeout should trigger quickly, took ${timedElapsed}ms", timedElapsed < 1_500)
        expectError("插件调用超时（100 毫秒）") {
            runBlocking { timeoutService.resolveTrackStream(withoutExisting.sourceId, withoutExisting) }
        }

        // Non-JSON data -> parse error -> fallback.
        gateway.handler = { okResponse("not json") }
        assertEquals(existingUrl, service(gateway).resolveTrackStream(withExisting.sourceId, withExisting).url)
        expectError("插件返回数据无效") {
            runBlocking { service(gateway).resolveTrackStream(withoutExisting.sourceId, withoutExisting) }
        }
    }

    @Test
    fun `resolve never falls back for unavailable or capability-less plugins`() = runBlocking {
        val track = testTrack(streamUrl = "https://example.com/old.mp3")

        val unavailableGateway = FakeGateway(emptySet())
        val unavailable = runCatching {
            service(unavailableGateway).resolveTrackStream(track.sourceId, track)
        }.exceptionOrNull()
        assertTrue(unavailable is OnlinePluginException.Unavailable)

        val noCapability = FakeGateway(setOf("com.example.source"))
        noCapability.handler = { throw OnlinePluginException.MissingCapability("com.example.source") }
        val missing = runCatching {
            service(noCapability).resolveTrackStream(track.sourceId, track)
        }.exceptionOrNull()
        assertTrue(missing is OnlinePluginException.MissingCapability)
    }

    @Test
    fun `resolve rejects implausible resolved sizes`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = {
            resolveOk(streamUrl = "https://example.com/a.mp3", sizeBytes = 100_000L)
        }
        val track = testTrack()
        expectError("解析结果大小无效：100000 字节") {
            runBlocking { service(gateway).resolveTrackStream(track.sourceId, track) }
        }
    }

    // ------------------------------------------------------------------ playback cache

    @Test
    fun `acquire caches by source and id without refetching`() = runBlocking {
        val mp3 = syntheticMp3(100)
        server.enqueue(audioResponse(mp3))
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { call ->
            resolveOk(streamUrl = server.url("/audio/track-1.mp3").toString())
        }
        val service = service(gateway)
        val cacheDir = tmp.newFolder("cache")
        val track = testTrack(sourceId = "com.example.source", id = "track-1")

        val first = service.acquireOnlineAudio(track, cacheDir)
        val hash = fnv1a64Hex("com.example.source", "track-1")
        assertEquals(File(File(File(cacheDir, "remote"), "com.example.source"), "$hash.mp3").path, first.path)
        assertArrayEquals(mp3, first.readBytes())
        assertEquals(1, gateway.calls.size)
        assertEquals(1, server.requestCount)
        assertEquals("/audio/track-1.mp3", server.takeRequest().path)

        val second = service.acquireOnlineAudio(track, cacheDir)
        assertEquals(first.path, second.path)
        assertEquals(1, gateway.calls.size)
        assertEquals(1, server.requestCount)
        assertEquals(0, File(first.parentFile, "").listFiles()!!.count { it.name.endsWith(".part") })
    }

    @Test
    fun `acquire reuses cached file with any known extension without calling plugin`() = runBlocking {
        val cacheDir = tmp.newFolder("cache")
        val sourceDir = File(File(cacheDir, "remote"), "com.example.source")
        sourceDir.mkdirs()
        val hash = fnv1a64Hex("com.example.source", "track-1")
        val cached = File(sourceDir, "$hash.flac").apply { writeBytes(syntheticMp3(100)) }
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { error("must not resolve when cached") }
        val result = service(gateway).acquireOnlineAudio(testTrack(id = "track-1"), cacheDir)
        assertEquals(cached.path, result.path)
        assertTrue(gateway.calls.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `acquire ignores part files and replaces them with a complete cache entry`() = runBlocking {
        val mp3 = syntheticMp3(100)
        val cacheDir = tmp.newFolder("cache")
        val sourceDir = File(File(cacheDir, "remote"), "com.example.source")
        sourceDir.mkdirs()
        val hash = fnv1a64Hex("com.example.source", "track-1")
        val stalePart = File(sourceDir, "$hash.mp3.part").apply { writeBytes(ByteArray(16)) }
        server.enqueue(audioResponse(mp3))
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk(streamUrl = server.url("/audio/track-1.mp3").toString()) }
        val result = service(gateway).acquireOnlineAudio(testTrack(id = "track-1"), cacheDir)
        assertArrayEquals(mp3, result.readBytes())
        assertFalse(stalePart.exists())
        assertTrue(result.name == "$hash.mp3")
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `acquire derives cache extension from content type when url has none`() = runBlocking {
        val mp3 = syntheticMp3(100)
        server.enqueue(audioResponse(mp3, contentType = "audio/flac"))
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk(streamUrl = server.url("/stream").toString()) }
        val cacheDir = tmp.newFolder("cache")
        val track = testTrack(id = "track-ct")
        val result = service(gateway).acquireOnlineAudio(track, cacheDir)
        val hash = fnv1a64Hex(track.sourceId, track.id)
        assertEquals("$hash.flac", result.name)
        assertArrayEquals(mp3, result.readBytes())
    }

    @Test
    fun `acquire wraps errors and deletes short or failed downloads`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        val service = service(gateway)
        val cacheDir = tmp.newFolder("cache")
        val track = testTrack(id = "track-err")
        val hash = fnv1a64Hex(track.sourceId, track.id)
        val sourceDir = File(File(cacheDir, "remote"), "com.example.source")

        // Short body.
        gateway.handler = { resolveOk(streamUrl = server.url("/short.mp3").toString()) }
        server.enqueue(audioResponse(ByteArray(1024)))
        expectError("获取音频失败：音频过短，可能是提示音或试听片段") {
            runBlocking { service.acquireOnlineAudio(track, cacheDir) }
        }
        assertEquals(0, sourceDir.listFiles()!!.count { it.name.startsWith(hash) })

        // HTTP error.
        server.enqueue(MockResponse().setResponseCode(404).setBody("missing"))
        expectError("获取音频失败：HTTP 404") {
            runBlocking { service.acquireOnlineAudio(track, cacheDir) }
        }
        assertEquals(0, sourceDir.listFiles()!!.count { it.name.startsWith(hash) })

        // Plugin unavailable.
        val unavailable = service(FakeGateway(emptySet()))
        expectError("获取音频失败：在线搜索插件未安装或已停用：com.example.source") {
            runBlocking { unavailable.acquireOnlineAudio(track, cacheDir) }
        }

        // Resolve failure without existing URL.
        gateway.handler = { throw OnlinePluginException.InvocationFailed("插件调用失败：boom") }
        expectError("获取音频失败：插件调用失败：boom") {
            runBlocking { service.acquireOnlineAudio(track, cacheDir) }
        }

        // Resolve failure falls back to an existing valid stream URL.
        server.enqueue(audioResponse(syntheticMp3(100)))
        val withExisting = track.copy(streamUrl = server.url("/fallback.mp3").toString())
        val result = service(gateway).acquireOnlineAudio(withExisting, cacheDir)
        assertArrayEquals(syntheticMp3(100), result.readBytes())
        val paths = generateSequence { server.takeRequest(10, java.util.concurrent.TimeUnit.MILLISECONDS) }
            .map { it.path }
            .toList()
        assertEquals("/fallback.mp3", paths.last())
    }

    // ------------------------------------------------------------------ download

    @Test
    fun `download publishes audio embeds cover and forwards plugin data`() = runBlocking {
        val audio = largeFlac()
        server.enqueue(audioResponse(audio, contentType = "audio/flac"))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(okio.Buffer().write(TEST_PNG_1X1)),
        )
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { call ->
            resolveOk(streamUrl = server.url("/files/audio.flac").toString())
        }
        val dir = tmp.newFolder("dl")
        val directory = FileDownloadDirectory(dir)
        val track = testTrack(
            sourceId = "com.example.source",
            id = "track-dl",
            title = "合成曲目",
            artist = "示例歌手",
            album = "示例专辑",
            format = "flac",
            coverUrl = server.url("/cover.png").toString(),
            pluginData = buildJsonObject { put("d", "x") },
        )
        val outcome = service(gateway).downloadOnlineTrack(track, directory)
        assertEquals("合成曲目 - 示例歌手.flac", outcome.fileName)
        assertNull(outcome.coverWarning)
        assertEquals(File(dir, "合成曲目 - 示例歌手.flac").path, outcome.location)
        val published = File(outcome.location)
        assertTrue(published.isFile)
        val parsed = TagReader.read(published.readBytes(), "flac")
        assertNotNull(parsed)
        assertArrayEquals(TEST_PNG_1X1, parsed!!.coverBytes)
        assertEquals("image/png", parsed.coverMime)
        assertEquals("合成曲目", parsed.title)
        assertEquals("示例歌手", parsed.artist)
        assertEquals(listOf("合成曲目 - 示例歌手.flac"), audioFiles(dir))

        // Plugin resolve received plugin_data and the host HTTP requests used the desktop UA.
        val params = resolveTrackObject(gateway.calls.single().paramsJson)
        assertEquals("x", params["plugin_data"]!!.jsonObject["d"]!!.jsonPrimitive.content)
        val audioReq = server.takeRequest()
        val coverReq = server.takeRequest()
        assertEquals("/files/audio.flac", audioReq.path)
        assertEquals(ONLINE_USER_AGENT, audioReq.getHeader("User-Agent"))
        assertEquals("/cover.png", coverReq.path)
        assertEquals(ONLINE_USER_AGENT, coverReq.getHeader("User-Agent"))
    }

    @Test
    fun `download cover failures only set cover warning and keep audio intact`() = runBlocking {
        val audio = largeFlac()
        server.enqueue(audioResponse(audio, contentType = "audio/flac"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("missing"))
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk(streamUrl = server.url("/a.flac").toString()) }
        val dir = tmp.newFolder("dl-404")
        val track = testTrack(
            title = "标题",
            artist = "歌手",
            format = "flac",
            coverUrl = server.url("/cover.png").toString(),
        )
        val outcome = service(gateway).downloadOnlineTrack(track, FileDownloadDirectory(dir))
        assertEquals("标题 - 歌手.flac", outcome.fileName)
        assertEquals("下载封面失败：HTTP 404", outcome.coverWarning)
        assertArrayEquals(audio, File(outcome.location).readBytes())
        assertEquals(listOf("标题 - 歌手.flac"), audioFiles(dir))

        // Invalid cover URL is also only a warning.
        val audio2 = largeFlac()
        server.enqueue(audioResponse(audio2, contentType = "audio/flac"))
        val dir2 = tmp.newFolder("dl-invalid-cover")
        val track2 = testTrack(
            title = "标题",
            artist = "歌手",
            format = "flac",
            coverUrl = "ftp://example.com/cover.png",
        )
        gateway.handler = { resolveOk(streamUrl = server.url("/a.flac").toString()) }
        val outcome2 = service(gateway).downloadOnlineTrack(track2, FileDownloadDirectory(dir2))
        assertEquals("封面地址不是有效的 http/https URL", outcome2.coverWarning)
        assertArrayEquals(audio2, File(outcome2.location).readBytes())
        assertEquals(listOf("标题 - 歌手.flac"), audioFiles(dir2))
    }

    @Test
    fun `download cover embed failure for unsupported format is only a warning`() = runBlocking {
        val audio = syntheticBytes(40_000, seed = 4)
        server.enqueue(audioResponse(audio, contentType = "audio/ape"))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "image/png")
                .setBody(okio.Buffer().write(TEST_PNG_1X1)),
        )
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk(streamUrl = server.url("/audio.ape").toString()) }
        val dir = tmp.newFolder("dl-ape")
        val track = testTrack(
            title = "曲目",
            artist = "歌手",
            format = "ape",
            coverUrl = server.url("/cover.png").toString(),
        )
        val outcome = service(gateway).downloadOnlineTrack(track, FileDownloadDirectory(dir))
        assertEquals("曲目 - 歌手.ape", outcome.fileName)
        assertNotNull(outcome.coverWarning)
        assertTrue(outcome.coverWarning!!.isNotEmpty())
        assertArrayEquals(audio, File(outcome.location).readBytes())
        assertEquals(listOf("曲目 - 歌手.ape"), audioFiles(dir))
    }

    @Test
    fun `download prefers content type extension and uses unique non-overwriting names`() = runBlocking {
        val audio = syntheticMp3(100)
        server.enqueue(audioResponse(audio, contentType = "audio/mpeg"))
        server.enqueue(audioResponse(audio, contentType = "audio/mpeg"))
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk(streamUrl = server.url("/audio/audio.flac").toString()) }
        val dir = tmp.newFolder("dl-unique")
        val directory = FileDownloadDirectory(dir)
        val track = testTrack(title = "曲目", artist = "歌手", format = "wav")

        val first = service(gateway).downloadOnlineTrack(track, directory)
        val second = service(gateway).downloadOnlineTrack(track, directory)
        assertEquals("曲目 - 歌手.mp3", first.fileName)
        assertEquals("曲目 - 歌手 (1).mp3", second.fileName)
        assertArrayEquals(audio, File(first.location).readBytes())
        assertArrayEquals(audio, File(second.location).readBytes())
        assertEquals(listOf("曲目 - 歌手 (1).mp3", "曲目 - 歌手.mp3"), audioFiles(dir))
    }

    @Test
    fun `download infers extension from url and track format aliases`() = runBlocking {
        val audio = syntheticMp3(100)
        // URL without extension -> track.format mapping mp4 -> m4a.
        server.enqueue(audioResponse(audio, contentType = "application/octet-stream"))
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk(streamUrl = server.url("/download").toString()) }
        val dir = tmp.newFolder("dl-fmt")
        val track = testTrack(title = "曲目", artist = "歌手", format = "mp4")
        val outcome = service(gateway).downloadOnlineTrack(track, FileDownloadDirectory(dir))
        assertEquals("曲目 - 歌手.m4a", outcome.fileName)
        assertArrayEquals(audio, File(outcome.location).readBytes())

        // Original/final URL extension wins over track.format.
        server.enqueue(audioResponse(audio, contentType = "application/octet-stream"))
        gateway.handler = { resolveOk(streamUrl = server.url("/x.ogg?token=1").toString()) }
        val dir2 = tmp.newFolder("dl-url")
        val outcome2 = service(gateway).downloadOnlineTrack(track, FileDownloadDirectory(dir2))
        assertEquals("曲目 - 歌手.ogg", outcome2.fileName)
    }

    @Test
    fun `download errors are validated and leave no temp or partial files`() = runBlocking {
        val gateway = FakeGateway(setOf("com.example.source"))
        val service = service(gateway)
        val track = testTrack()

        // Unplayable track fails before directory creation or resolve.
        val unplayableDir = File(tmp.root, "unplayable")
        gateway.handler = { error("must not resolve unplayable track") }
        expectError("下载失败：该歌曲不可下载：未找到完整直链或仅试听片段") {
            runBlocking {
                service.downloadOnlineTrack(
                    track.copy(playable = false, hiddenReason = HiddenReason.TRIAL_CLIP),
                    FileDownloadDirectory(unplayableDir),
                )
            }
        }
        assertFalse(unplayableDir.exists())
        assertTrue(gateway.calls.isEmpty())

        // Empty directory fails before resolve.
        expectError("下载失败：下载目录不能为空") {
            runBlocking { service.downloadOnlineTrack(track, FileDownloadDirectory("")) }
        }
        assertTrue(gateway.calls.isEmpty())

        // Unknown extension.
        gateway.handler = { resolveOk(streamUrl = server.url("/stream").toString()) }
        val dir = tmp.newFolder("dl-errors")
        server.enqueue(audioResponse(syntheticMp3(100), contentType = "application/octet-stream"))
        expectError("下载失败：无法确定音频格式扩展名") {
            runBlocking { service.downloadOnlineTrack(track.copy(format = "bin"), FileDownloadDirectory(dir)) }
        }
        assertTrue(audioFiles(dir).isEmpty())

        // Non-audio content type.
        server.enqueue(
            MockResponse().setResponseCode(200)
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html>blocked</html>"),
        )
        gateway.handler = { resolveOk(streamUrl = server.url("/a.mp3").toString()) }
        expectError("下载失败：服务器返回的不是音频（Content-Type: text/html）") {
            runBlocking { service.downloadOnlineTrack(track, FileDownloadDirectory(dir)) }
        }
        assertTrue(audioFiles(dir).isEmpty())

        // HTTP error.
        server.enqueue(MockResponse().setResponseCode(404).setBody("missing"))
        expectError("下载失败：HTTP 404") {
            runBlocking { service.downloadOnlineTrack(track, FileDownloadDirectory(dir)) }
        }
        assertTrue(audioFiles(dir).isEmpty())

        // Short body (< 32 KiB).
        server.enqueue(audioResponse(ByteArray(2048)))
        expectError("下载失败：音频过短，可能是提示音或试听片段") {
            runBlocking { service.downloadOnlineTrack(track, FileDownloadDirectory(dir)) }
        }
        assertTrue(audioFiles(dir).isEmpty())

        // Resolve failure without fallback URL.
        gateway.handler = { throw OnlinePluginException.InvocationFailed("插件调用失败：boom") }
        expectError("下载失败：插件调用失败：boom") {
            runBlocking { service.downloadOnlineTrack(track, FileDownloadDirectory(dir)) }
        }
        assertTrue(audioFiles(dir).isEmpty())

        // Unavailable plugin.
        expectError("下载失败：在线搜索插件未安装或已停用：com.example.source") {
            runBlocking {
                service(FakeGateway(emptySet())).downloadOnlineTrack(track, FileDownloadDirectory(dir))
            }
        }
        assertTrue(audioFiles(dir).isEmpty())

        // Missing capability.
        gateway.handler = { throw OnlinePluginException.MissingCapability("com.example.source") }
        expectError("下载失败：插件 com.example.source 未声明 online-search 能力") {
            runBlocking { service.downloadOnlineTrack(track, FileDownloadDirectory(dir)) }
        }
        assertTrue(audioFiles(dir).isEmpty())

        // Invalid resolved size.
        gateway.handler = { resolveOk(streamUrl = server.url("/a.mp3").toString(), sizeBytes = 100_000L) }
        expectError("下载失败：解析结果大小无效：100000 字节") {
            runBlocking { service.downloadOnlineTrack(track, FileDownloadDirectory(dir)) }
        }
        assertTrue(audioFiles(dir).isEmpty())
    }

    @Test
    fun `download falls back to existing stream url when resolve fails`() = runBlocking {
        val audio = syntheticMp3(100)
        server.enqueue(audioResponse(audio, contentType = "audio/mpeg"))
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { throw OnlinePluginException.InvocationFailed("插件调用失败：boom") }
        val dir = tmp.newFolder("dl-fallback")
        val track = testTrack(
            title = "曲目",
            artist = "歌手",
            format = "mp3",
            streamUrl = server.url("/fallback.mp3").toString(),
        )
        val outcome = service(gateway).downloadOnlineTrack(track, FileDownloadDirectory(dir))
        assertEquals("曲目 - 歌手.mp3", outcome.fileName)
        assertArrayEquals(audio, File(outcome.location).readBytes())
        assertEquals("/fallback.mp3", server.takeRequest().path)
    }

    @Test
    fun `concurrent downloads with the same title publish distinct files`() = runBlocking {
        val audio = syntheticMp3(100)
        repeat(4) { server.enqueue(audioResponse(audio, contentType = "audio/mpeg")) }
        val gateway = FakeGateway(setOf("com.example.source"))
        gateway.handler = { resolveOk(streamUrl = server.url("/audio/audio.mp3").toString()) }
        val dir = tmp.newFolder("dl-concurrent")
        val directory = FileDownloadDirectory(dir)
        val track = testTrack(title = "同名曲目", artist = "歌手", format = "mp3")
        val service = service(gateway)
        val outcomes = (0 until 4).map {
            async(Dispatchers.Default) { service.downloadOnlineTrack(track, directory) }
        }.awaitAll()
        val names = outcomes.map { it.fileName }.toSet()
        assertEquals(4, names.size)
        assertTrue(names.contains("同名曲目 - 歌手.mp3"))
        assertEquals(4, audioFiles(dir).size)
        assertTrue(audioFiles(dir).none { it.endsWith(".part") })
        for (outcome in outcomes) {
            assertArrayEquals(audio, File(outcome.location).readBytes())
        }
    }
}
