package com.janeluo.tuneunseal.online

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

/** Synthetic 1x1 PNG used for cover tests (no real artwork). */
val TEST_PNG_1X1: ByteArray = byteArrayOf(
    0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
    0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
    0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
    0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
    0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
    0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
    0x42, 0x60, 0x82.toByte(),
)

/** Deterministic synthetic bytes (never real audio) of [size] starting with [seed]. */
fun syntheticBytes(size: Int, seed: Int = 0): ByteArray =
    ByteArray(size) { i -> ((i * 31 + seed * 17 + 7) and 0xFF).toByte() }

/** Synthetic MPEG1 Layer III 128 kbps 44.1 kHz frames (417 bytes each). */
fun syntheticMp3(frameCount: Int = 100): ByteArray {
    val out = ByteArrayOutputStream()
    val frame = ByteArray(417)
    frame[0] = 0xFF.toByte()
    frame[1] = 0xFB.toByte()
    frame[2] = 0x90.toByte()
    frame[3] = 0x00
    repeat(frameCount) { out.write(frame) }
    return out.toByteArray()
}

/** Minimal synthetic FLAC container with STREAMINFO + VORBIS_COMMENT + fake audio. */
fun syntheticFlac(title: String = "曲目", artist: String = "歌手"): ByteArray {
    val out = ByteArrayOutputStream()
    out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
    val sampleRate = 44100
    val durationMs = 1000L
    val totalSamples = sampleRate.toLong() * durationMs / 1000L
    val streamInfo = ByteArray(34)
    streamInfo[0] = 0x10
    streamInfo[2] = 0x10
    val packed = (sampleRate.toLong() shl 44) or
        (0L shl 41) or
        ((16 - 1).toLong() shl 36) or
        totalSamples
    for (i in 0 until 8) {
        streamInfo[10 + i] = ((packed ushr (56 - i * 8)) and 0xFF).toByte()
    }
    writeFlacBlock(out, 0, streamInfo, last = false)
    val entries = ArrayList<String>()
    if (title.isNotEmpty()) entries.add("TITLE=$title")
    if (artist.isNotEmpty()) entries.add("ARTIST=$artist")
    val comment = ByteArrayOutputStream().apply {
        val vendor = "test-vendor".toByteArray(StandardCharsets.UTF_8)
        writeLe32(this, vendor.size)
        write(vendor)
        writeLe32(this, entries.size)
        for (entry in entries) {
            val bytes = entry.toByteArray(StandardCharsets.UTF_8)
            writeLe32(this, bytes.size)
            write(bytes)
        }
    }.toByteArray()
    writeFlacBlock(out, 4, comment, last = true)
    out.write(ByteArray(64) { it.toByte() })
    return out.toByteArray()
}

private fun writeFlacBlock(out: ByteArrayOutputStream, type: Int, body: ByteArray, last: Boolean) {
    out.write((if (last) 0x80 else 0) or type)
    out.write((body.size ushr 16) and 0xFF)
    out.write((body.size ushr 8) and 0xFF)
    out.write(body.size and 0xFF)
    out.write(body)
}

private fun writeLe32(out: ByteArrayOutputStream, value: Int) {
    out.write(value and 0xFF)
    out.write((value ushr 8) and 0xFF)
    out.write((value ushr 16) and 0xFF)
    out.write((value ushr 24) and 0xFF)
}

/** Build a plugin invocation response with JSON data text. */
fun okResponse(dataJson: String): PluginInvocationResponse =
    PluginInvocationResponse(ok = true, dataJson = dataJson, errorCode = null, errorMessage = null)

fun okResponse(data: kotlinx.serialization.json.JsonElement): PluginInvocationResponse =
    okResponse(Json.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), data))

fun errorResponse(code: String, message: String): PluginInvocationResponse =
    PluginInvocationResponse(ok = false, dataJson = null, errorCode = code, errorMessage = message)

/**
 * Programmable [OnlinePluginGateway] for tests. Tracks every call and can be
 * configured per source with an arbitrary handler (including blocking/timeouts).
 */
class FakeGateway(
    available: Set<String> = emptySet(),
) : OnlinePluginGateway {
    val available: MutableSet<String> = available.toMutableSet()
    val calls = CopyOnWriteArrayList<Call>()

    data class Call(val sourceId: String, val method: String, val paramsJson: String, val timeoutMs: Long)

    var handler: (Call) -> PluginInvocationResponse = { call ->
        throw IllegalStateException("unexpected call: $call")
    }

    override fun isAvailable(sourceId: String): Boolean = sourceId in available

    override fun call(
        sourceId: String,
        method: String,
        paramsJson: String,
        timeoutMs: Long,
    ): PluginInvocationResponse {
        if (sourceId !in available) throw OnlinePluginException.Unavailable(sourceId)
        val call = Call(sourceId, method, paramsJson, timeoutMs)
        calls.add(call)
        return handler(call)
    }
}

/** Extract a string field from `{"track":{...}}` resolve params. */
fun resolveTrackId(paramsJson: String): String =
    Json.parseToJsonElement(paramsJson).jsonObject["track"]!!.jsonObject["id"]!!.jsonPrimitive.content

fun resolveTrackObject(paramsJson: String) =
    Json.parseToJsonElement(paramsJson).jsonObject["track"]!!.jsonObject

fun searchQuery(paramsJson: String): String =
    Json.parseToJsonElement(paramsJson).jsonObject["query"]!!.jsonPrimitive.content

fun searchLimit(paramsJson: String): Int =
    Json.parseToJsonElement(paramsJson).jsonObject["limit"]!!.jsonPrimitive.content.toInt()

fun testTrack(
    sourceId: String = "com.example.source",
    id: String = "track-1",
    title: String = "合成曲目",
    artist: String = "示例歌手",
    album: String = "示例专辑",
    durationMs: Long = 240_000L,
    format: String = "mp3",
    sizeBytes: Long = 4_000_000L,
    coverUrl: String? = null,
    streamUrl: String? = null,
    playable: Boolean = true,
    hiddenReason: HiddenReason? = null,
    pluginData: kotlinx.serialization.json.JsonElement? = null,
): OnlineTrack = OnlineTrack(
    sourceId = sourceId,
    id = id,
    title = title,
    artist = artist,
    album = album,
    durationMs = durationMs,
    format = format,
    sizeBytes = sizeBytes,
    coverUrl = coverUrl,
    streamUrl = streamUrl,
    playable = playable,
    hiddenReason = hiddenReason,
    pluginData = pluginData,
)

fun testConfig(
    probeMs: Long = 1_000L,
    probeBudgetMs: Long = 3_000L,
    searchMs: Long = 2_000L,
    resolveMs: Long = 2_000L,
    connectMs: Long = 1_000L,
    downloadMs: Long = 4_000L,
    audioProbeMs: Long = 1_000L,
    allowPrivateNetwork: Boolean = true,
): OnlineConfig = OnlineConfig(
    timeouts = OnlineTimeouts(
        connectMs = connectMs,
        searchMs = searchMs,
        probeMs = probeMs,
        probeBudgetMs = probeBudgetMs,
        resolveMs = resolveMs,
        audioProbeMs = audioProbeMs,
        downloadMs = downloadMs,
    ),
    allowPrivateNetwork = allowPrivateNetwork,
)
