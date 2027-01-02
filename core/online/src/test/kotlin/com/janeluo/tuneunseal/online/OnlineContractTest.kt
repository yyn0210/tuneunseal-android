package com.janeluo.tuneunseal.online

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OnlineContractTest {

    private fun expectError(contains: String, block: () -> Unit) {
        try {
            block()
            fail("expected OnlineException containing '$contains'")
        } catch (e: OnlineException) {
            assertTrue("message '${e.message}' should contain '$contains'", e.message!!.contains(contains))
        }
    }

    private fun trackJson(
        id: String = "t1",
        title: String = "标题",
        artist: String = "歌手",
        album: String = "专辑",
        format: String = "mp3",
        extra: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("duration_ms", 200_000L)
        put("format", format)
        put("size_bytes", 3_000_000L)
        extra?.invoke(this)
    }

    // ---- search params

    @Test
    fun `build search params trims clamps and validates query`() {
        val params = OnlineContract.buildSearchParams("  周杰伦  ", 20)
        assertEquals("周杰伦", params["query"]!!.toString().trim('"'))
        assertEquals(20, params["limit"]!!.toString().toInt())
        // limit 0 defaults to 20; above 50 clamps to 50.
        assertEquals(20, OnlineContract.buildSearchParams("q", 0)["limit"]!!.toString().toInt())
        assertEquals(50, OnlineContract.buildSearchParams("q", 80)["limit"]!!.toString().toInt())
        expectError("搜索关键词不能为空") { OnlineContract.buildSearchParams("   ", 10) }
        val long = "音".repeat(201)
        expectError("搜索关键词过长（最多 200 个字符）") { OnlineContract.buildSearchParams(long, 10) }
        // 200 code points is accepted (surrogate pairs count as one character).
        OnlineContract.buildSearchParams("😀".repeat(200), 10)
    }

    @Test
    fun `parse search params mirrors contract`() {
        assertEquals(SearchParams("q", 20), OnlineContract.parseSearchParams(buildJsonObject { put("query", " q ") }))
        assertEquals(SearchParams("q", 5), OnlineContract.parseSearchParams(buildJsonObject { put("query", "q"); put("limit", 5) }))
        expectError("search 参数必须是 JSON 对象") { OnlineContract.parseSearchParams(buildJsonArray { }) }
        expectError("search 参数缺少字符串字段 query") { OnlineContract.parseSearchParams(buildJsonObject { }) }
        expectError("query 长度必须在 1-200 个字符之间") {
            OnlineContract.parseSearchParams(buildJsonObject { put("query", "   ") })
        }
        expectError("limit 必须是 1-50 之间的整数") {
            OnlineContract.parseSearchParams(buildJsonObject { put("query", "q"); put("limit", 51) })
        }
        expectError("limit 必须是 1-50 之间的整数") {
            OnlineContract.parseSearchParams(buildJsonObject { put("query", "q"); put("limit", 0) })
        }
    }

    // ---- search response

    @Test
    fun `parse search response fills source id and supports legacy defaults`() {
        val response = buildJsonObject {
            putJsonArray("tracks") {
                add(
                    buildJsonObject {
                        put("id", "t1")
                        put("title", "标题")
                        put("format", "mp3")
                    },
                )
                add(trackJson(id = "t2", extra = { put("stream_url", "https://example.com/a.mp3") }))
            }
        }
        val tracks = OnlineContract.parseSearchResponse(response, "com.example.source", 20)
        assertEquals(2, tracks.size)
        val first = tracks[0]
        assertEquals("com.example.source", first.sourceId)
        assertEquals("", first.artist)
        assertEquals("", first.album)
        assertEquals(0L, first.durationMs)
        assertEquals("mp3", first.format)
        assertEquals(0L, first.sizeBytes)
        assertTrue(first.playable)
        assertNull(first.coverUrl)
        assertNull(first.streamUrl)
        assertNull(first.hiddenReason)
        assertNull(first.pluginData)
        assertEquals("https://example.com/a.mp3", tracks[1].streamUrl)
    }

    @Test
    fun `parse search response rejects malformed payloads and tracks`() {
        expectError("search 响应必须是 JSON 对象") {
            OnlineContract.parseSearchResponse(buildJsonArray { }, "p", 20)
        }
        expectError("search 响应缺少 tracks 数组") {
            OnlineContract.parseSearchResponse(buildJsonObject { }, "p", 20)
        }
        expectError("search 响应的 tracks 必须是数组") {
            OnlineContract.parseSearchResponse(buildJsonObject { put("tracks", "x") }, "p", 20)
        }
        // limit caps accepted list length (min(limit,50)).
        val tooMany = buildJsonObject {
            putJsonArray("tracks") {
                repeat(6) { add(trackJson(id = "id$it")) }
            }
        }
        expectError("插件返回的曲目数量 6 超过上限 5") {
            OnlineContract.parseSearchResponse(tooMany, "p", 5)
        }
        // limit == 0 means default limit 20.
        val twentyOne = buildJsonObject {
            putJsonArray("tracks") {
                repeat(21) { add(trackJson(id = "id$it")) }
            }
        }
        expectError("插件返回的曲目数量 21 超过上限 20") {
            OnlineContract.parseSearchResponse(twentyOne, "p", 0)
        }

        fun single(vararg tracks: JsonObject) = buildJsonObject {
            putJsonArray("tracks") { tracks.forEach { add(it) } }
        }

        expectError("第 1 条曲目格式无效") {
            OnlineContract.parseSearchResponse(single(buildJsonObject { put("title", "no id") }), "p", 20)
        }
        expectError("第 1 条曲目无效：id 不能为空") {
            OnlineContract.parseSearchResponse(single(trackJson(id = "   ")), "p", 20)
        }
        expectError("第 1 条曲目无效：id 过长（最多 128 个字符）") {
            OnlineContract.parseSearchResponse(single(trackJson(id = "a".repeat(129))), "p", 20)
        }
        expectError("第 1 条曲目无效：id 不能包含控制字符") {
            OnlineContract.parseSearchResponse(single(trackJson(id = "a\u0007b")), "p", 20)
        }
        expectError("第 1 条曲目无效：title 不能为空") {
            OnlineContract.parseSearchResponse(single(trackJson(title = "  ")), "p", 20)
        }
        expectError("第 1 条曲目无效：title 过长（最多 256 个字符）") {
            OnlineContract.parseSearchResponse(single(trackJson(title = "a".repeat(257))), "p", 20)
        }
        expectError("第 1 条曲目无效：artist 过长（最多 256 个字符）") {
            OnlineContract.parseSearchResponse(single(trackJson(artist = "a".repeat(257))), "p", 20)
        }
        expectError("第 1 条曲目无效：album 不能包含控制字符") {
            OnlineContract.parseSearchResponse(single(trackJson(album = "a\u0001b")), "p", 20)
        }
        // Newline and tab are allowed in text fields.
        OnlineContract.parseSearchResponse(single(trackJson(title = "a\nb\tc")), "p", 20)
        // Artist/album may be empty.
        OnlineContract.parseSearchResponse(single(trackJson(artist = "", album = "")), "p", 20)

        expectError("第 1 条曲目无效：format 不能为空") {
            OnlineContract.parseSearchResponse(single(trackJson(format = "")), "p", 20)
        }
        expectError("第 1 条曲目无效：format 过长（最多 16 个字符）") {
            OnlineContract.parseSearchResponse(single(trackJson(format = "a".repeat(17))), "p", 20)
        }
        expectError("第 1 条曲目无效：format 只能包含字母、数字、连字符和下划线：mp3!") {
            OnlineContract.parseSearchResponse(single(trackJson(format = "mp3!")), "p", 20)
        }
        expectError("第 1 条曲目无效：cover_url 无效：仅允许 http 或 https 地址") {
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = { put("cover_url", "ftp://example.com/c.jpg") })),
                "p",
                20,
            )
        }
        expectError("cover_url 无效：禁止访问本机、内网或链路本地地址：localhost") {
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = { put("cover_url", "http://localhost/c.jpg") })),
                "p",
                20,
            )
        }
        expectError("stream_url 无效：禁止访问本机、内网或链路本地地址：10.0.0.1") {
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = { put("stream_url", "http://10.0.0.1/a.mp3") })),
                "p",
                20,
            )
        }
        expectError("hidden_reason 不能为空") {
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = { put("hidden_reason", " ") })),
                "p",
                20,
            )
        }
        expectError("hidden_reason 过长（最多 64 个字符）") {
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = { put("hidden_reason", "x".repeat(65)) })),
                "p",
                20,
            )
        }
        expectError("playable") {
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = { put("playable", "yes") })),
                "p",
                20,
            )
        }
        expectError("playable") {
            OnlineContract.parseSearchResponse(
                single(buildJsonObject {
                    put("id", "t")
                    put("title", "t")
                    put("playable", kotlinx.serialization.json.JsonNull)
                }),
                "p",
                20,
            )
        }
        expectError("plugin_data 过大") {
            val big = "x".repeat(MAX_PLUGIN_DATA_BYTES)
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = {
                    putJsonObject("plugin_data") { put("blob", big) }
                })),
                "p",
                20,
            )
        }
        expectError("duration_ms") {
            OnlineContract.parseSearchResponse(
                single(trackJson(extra = { put("duration_ms", -1) })),
                "p",
                20,
            )
        }
    }

    @Test
    fun `plugin data round trips through resolve params and legacy null is optional`() {
        val data = buildJsonObject {
            put("hash", "abc")
            put("quality", "flac")
        }
        val track = testTrack(pluginData = data, hiddenReason = HiddenReason.TRIAL_CLIP, playable = false)
        val params = OnlineContract.buildResolveParams(OnlineContract.onlineTrackToPluginTrack(track))
        val parsed = OnlineContract.parseResolveParams(params, "p")
        assertEquals("abc", parsed.pluginData!!.let { (it as JsonObject)["hash"]!!.toString().trim('"') })
        assertEquals("trial_clip", parsed.hiddenReason)
        assertFalse(parsed.playable)
        assertEquals("p", parsed.sourceId)
        // Legacy JSON without plugin_data deserializes with null.
        val legacy = OnlineContract.parseResolveParams(
            buildJsonObject { put("track", trackJson()) },
            "p",
        )
        assertNull(legacy.pluginData)
        expectError("resolve 参数必须是 JSON 对象") {
            OnlineContract.parseResolveParams(buildJsonArray { }, "p")
        }
        expectError("resolve 参数缺少 track 对象") {
            OnlineContract.parseResolveParams(buildJsonObject { }, "p")
        }
        expectError("resolve 参数的 track 必须是对象") {
            OnlineContract.parseResolveParams(buildJsonObject { put("track", "x") }, "p")
        }
        expectError("resolve 参数的 track 格式无效") {
            OnlineContract.parseResolveParams(buildJsonObject { putJsonObject("track") { } }, "p")
        }
        expectError("resolve 参数的 track 无效：id 不能为空") {
            OnlineContract.parseResolveParams(
                buildJsonObject { put("track", trackJson(id = "")) },
                "p",
            )
        }
    }

    @Test
    fun `resolve response optional fields and validation`() {
        assertEquals(
            ResolveResult(),
            OnlineContract.parseResolveResponse(buildJsonObject { }),
        )
        val full = OnlineContract.parseResolveResponse(
            buildJsonObject {
                put("stream_url", "https://example.com/a.flac")
                put("format", "flac")
                put("size_bytes", 12_345_678L)
                put("cover_url", "https://example.com/c.png")
            },
        )
        assertEquals("https://example.com/a.flac", full.streamUrl)
        assertEquals("flac", full.format)
        assertEquals(12_345_678L, full.sizeBytes)
        assertEquals("https://example.com/c.png", full.coverUrl)
        // Explicit nulls are absent.
        val nulls = OnlineContract.parseResolveResponse(
            buildJsonObject {
                put("stream_url", kotlinx.serialization.json.JsonNull)
                put("format", kotlinx.serialization.json.JsonNull)
                put("size_bytes", kotlinx.serialization.json.JsonNull)
                put("cover_url", kotlinx.serialization.json.JsonNull)
            },
        )
        assertEquals(ResolveResult(), nulls)

        expectError("resolve 响应必须是 JSON 对象") {
            OnlineContract.parseResolveResponse(buildJsonArray { })
        }
        expectError("resolve 响应的 stream_url 必须是字符串或 null") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("stream_url", 5) })
        }
        expectError("resolve 响应的 stream_url 无效：仅允许 http 或 https 地址") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("stream_url", "ftp://example.com/a") })
        }
        expectError("resolve 响应的 cover_url 无效：禁止访问本机、内网或链路本地地址：127.0.0.1") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("cover_url", "http://127.0.0.1/a.jpg") })
        }
        expectError("resolve 响应的 format 必须是字符串") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("format", 1) })
        }
        expectError("resolve 响应的 format 长度必须为 1-16 个字符") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("format", "  ") })
        }
        expectError("resolve 响应的 format 无效：bad!") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("format", "bad!") })
        }
        expectError("resolve 响应的 size_bytes 必须是非负整数") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("size_bytes", -3) })
        }
        expectError("resolve 响应的 size_bytes 必须是非负整数") {
            OnlineContract.parseResolveResponse(buildJsonObject { put("size_bytes", "12") })
        }
        // Policy escape hatch allows loopback URLs for local mock servers.
        val local = OnlineContract.parseResolveResponseWithPolicy(
            buildJsonObject { put("stream_url", "http://127.0.0.1:8080/a.mp3") },
            allowPrivateNetwork = true,
        )
        assertNotNull(local.streamUrl)
    }

    @Test
    fun `validate url enforces length whitespace scheme and host policy`() {
        OnlineContract.validateUrl("stream_url", "https://example.com/a.mp3")
        OnlineContract.validateUrl("stream_url", "http://example.com:8080/a.mp3?x=1")
        OnlineContract.validateUrl("stream_url", "https://example.com/" + "a".repeat(2028))
        expectError("stream_url 无效：长度必须为 1-2048 个字符") {
            OnlineContract.validateUrl("stream_url", "")
        }
        expectError("stream_url 无效：长度必须为 1-2048 个字符") {
            OnlineContract.validateUrl("stream_url", "https://example.com/" + "a".repeat(2029))
        }
        expectError("stream_url 无效：不能包含空白或控制字符") {
            OnlineContract.validateUrl("stream_url", "https://example.com/a b.mp3")
        }
        expectError("stream_url 无效：不能包含空白或控制字符") {
            OnlineContract.validateUrl("stream_url", "https://example.com/a\n.mp3")
        }
        expectError("stream_url 无效：仅允许 http 或 https 地址") {
            OnlineContract.validateUrl("stream_url", "ftp://example.com/a.mp3")
        }
        expectError("stream_url 无效：不能包含空白或控制字符") {
            OnlineContract.validateUrl("stream_url", "not a url")
        }
        expectError("stream_url 无效：仅允许 http 或 https 地址") {
            OnlineContract.validateUrl("stream_url", "example.com/a.mp3")
        }
        expectError("stream_url 无效：禁止访问本机、内网或链路本地地址：[::1]") {
            OnlineContract.validateUrl("stream_url", "http://[::1]:8080/a.mp3")
        }
        expectError("禁止访问") {
            OnlineContract.validateUrl("cover_url", "http://192.168.1.1/a.jpg")
        }
        expectError("禁止访问") {
            OnlineContract.validateUrl("cover_url", "http://sub.localhost/a.jpg")
        }
        // Escape hatch disables host blocking only.
        OnlineContract.validateUrl("stream_url", "http://127.0.0.1:9/x", allowPrivateNetwork = true)
    }

    // ---- track helpers

    @Test
    fun `finalize hidden reason and trial clip heuristic`() {
        // Missing size/format -> NoLink.
        assertEquals(HiddenReason.NO_LINK, testTrack(format = "", sizeBytes = 0).finalized().hiddenReason)
        assertEquals(HiddenReason.NO_LINK, testTrack(format = "mp3", sizeBytes = 0).finalized().hiddenReason)
        // Over AUDIO_MAX_BYTES -> NoLink.
        assertEquals(
            HiddenReason.NO_LINK,
            testTrack(sizeBytes = AUDIO_MAX_BYTES + 1).finalized().hiddenReason,
        )
        // Plausible mp3 & lossless sizes are playable.
        assertTrue(testTrack(format = "mp3", sizeBytes = 4_000_000, durationMs = 240_000).finalized().playable)
        assertTrue(testTrack(format = "flac", sizeBytes = 30_000_000, durationMs = 240_000).finalized().playable)
        // mp3 < 5.5 KB/s for >= 60 s -> TrialClip.
        assertTrue(isTrialClip(240_000, 1_000_000, "mp3"))
        assertFalse(isTrialClip(59_999, 1_000, "mp3"))
        assertFalse(isTrialClip(240_000, 0, "mp3"))
        // Lossless threshold is 20 KB/s.
        assertTrue(isTrialClip(240_000, 4_000_000, "FLAC"))
        assertFalse(isTrialClip(240_000, 4_800_000, "flac"))
        assertTrue(isTrialClip(240_000, 4_800_000, "mp3") == false)
        assertEquals(
            HiddenReason.TRIAL_CLIP,
            testTrack(format = "mp3", sizeBytes = 1_000_000, durationMs = 240_000).finalized().hiddenReason,
        )
        assertEquals("src:id", testTrack(sourceId = "src", id = "id").key())
    }

    @Test
    fun `size format and filter helpers`() {
        assertEquals("", formatSizeText(0))
        assertEquals("512 KB", formatSizeText(512 * 1024))
        assertEquals("3.25 MB", formatSizeText(3_407_872))
        assertEquals("1.50 GB", formatSizeText((1.5 * 1_073_741_824).toLong()))

        assertEquals("flac", extFromUrl("https://x.com/a.FLAC?token=1"))
        assertEquals("mp3", extFromUrl("https://x.com/a.mp3"))
        assertEquals("mp3", extFromUrl("https://x.com/a.mp3?x=.flac"))
        assertNull(extFromUrl("https://x.com/a.mp3.bak"))
        assertNull(extFromUrl("https://x.com/a.mp3/"))

        val track = testTrack(title = "告白气球", artist = "周杰伦", album = "周杰伦的床边故事")
        assertTrue(onlineFilterMatches(track, ""))
        assertTrue(onlineFilterMatches(track, "   "))
        assertTrue(onlineFilterMatches(track, "告白"))
        assertTrue(onlineFilterMatches(track, "歌名:告白"))
        assertTrue(onlineFilterMatches(track, "title：告白"))
        assertTrue(onlineFilterMatches(track, "歌手:周杰伦"))
        assertTrue(onlineFilterMatches(track, "artist:周杰伦"))
        assertTrue(onlineFilterMatches(track, "专辑:床边"))
        assertTrue(onlineFilterMatches(track, "床边 告白"))
        assertTrue(onlineFilterMatches(track, "告白\u3000周杰伦"))
        assertFalse(onlineFilterMatches(track, "告白 林俊杰"))
        assertFalse(onlineFilterMatches(track, "歌手:告白"))
        // Plain colon inside value with empty field prefix is treated as a common term.
        assertFalse(onlineFilterMatches(track, ":告白"))
        assertTrue(onlineFilterMatches(testTrack(title = "a:b"), "a:b"))

        val tracks = listOf(
            testTrack(playable = true),
            testTrack(playable = false, hiddenReason = HiddenReason.NO_LINK),
            testTrack(playable = false, hiddenReason = HiddenReason.TRIAL_CLIP),
            testTrack(playable = false, hiddenReason = HiddenReason.NO_LINK),
        )
        assertEquals(2 to 1, onlineHiddenCounts(tracks))
    }

    @Test
    fun `ensure online search capability message`() {
        OnlineContract.ensureOnlineSearchCapability("p", true)
        expectError("插件 p 未声明 online-search 能力") {
            OnlineContract.ensureOnlineSearchCapability("p", false)
        }
    }
}
