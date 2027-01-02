package com.janeluo.tuneunseal.online

import kotlinx.serialization.json.JsonElement
import java.util.Locale

// ---------------------------------------------------------------------------
// Constants (desktop `online.rs` / `plugins/online_search.rs` parity)
// ---------------------------------------------------------------------------

/** Number of parallel probe workers during search stage B. */
const val PROBE_THREADS: Int = 12

/** Minimum size of a downloaded full track; shorter bodies are prompt/preview clips. */
const val MIN_DOWNLOADED_BYTES: Long = 32L * 1024L

/** Maximum accepted size of an online track and of any host audio transfer. */
const val AUDIO_MAX_BYTES: Long = 100L * 1024L * 1024L

/** Minimum audio size accepted from stage-B / stream resolution. */
const val MIN_AUDIO_BYTES: Long = 131_072L

/** Default HTTP user agent for host-side audio/cover transfers. */
const val ONLINE_USER_AGENT: String = "TuneUnseal/0.6.1"

/** User-facing online-search failure carrying a desktop-compatible message. */
class OnlineException(message: String) : Exception(message)

// ---------------------------------------------------------------------------
// Plugin source
// ---------------------------------------------------------------------------

/** One available online-search plugin source. */
data class OnlinePluginSource(
    val id: String,
    val name: String,
    val version: String,
)

/** Sort online sources deterministically by plugin ID and display name. */
fun sortOnlineSources(sources: List<OnlinePluginSource>): List<OnlinePluginSource> =
    sources.sortedWith(compareBy({ it.id }, { it.name }))

// ---------------------------------------------------------------------------
// Track models
// ---------------------------------------------------------------------------

/** Why a track is hidden from the default result list. */
enum class HiddenReason(val label: String) {
    NO_LINK("未找到直链"),
    TRIAL_CLIP("仅试听片段"),
}

/** Track object exchanged with `online-search` plugins (`PluginTrack`). */
data class PluginTrack(
    val id: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val format: String = "",
    val sizeBytes: Long = 0L,
    val coverUrl: String? = null,
    val streamUrl: String? = null,
    val playable: Boolean = true,
    val hiddenReason: String? = null,
    val pluginData: JsonElement? = null,
    val sourceId: String = "",
)

/** Parsed `search` request parameters. */
data class SearchParams(val query: String, val limit: Int)

/** Resolve response payload (all fields optional per the v1 contract). */
data class ResolveResult(
    val streamUrl: String? = null,
    val format: String? = null,
    val sizeBytes: Long? = null,
    val coverUrl: String? = null,
)

/** One normalized online search row. */
data class OnlineTrack(
    val sourceId: String,
    /** Source-specific identifier (hash, composite id, etc.). */
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    /** Lowercase audio container extension (`mp3`, `flac`, ...); empty if unknown. */
    val format: String,
    val sizeBytes: Long,
    val coverUrl: String? = null,
    /** Direct stream URL already resolved during probing (may be reused at playback). */
    val streamUrl: String? = null,
    /** Whether the track can be played as a full song (has size and is not a trial clip). */
    val playable: Boolean = true,
    /** Set when [playable] is false. */
    val hiddenReason: HiddenReason? = null,
    /** Opaque plugin-owned JSON forwarded back to `resolve`. */
    val pluginData: JsonElement? = null,
) {
    fun hasSize(): Boolean = format.trim().isNotEmpty() && sizeBytes > 0L

    fun isTrial(): Boolean = isTrialClip(durationMs, sizeBytes, format)

    /**
     * Recompute [playable] / [hiddenReason] from size, format and duration
     * (desktop `OnlineTrack::finalize`).
     */
    fun finalized(): OnlineTrack = when {
        !hasSize() || sizeBytes > AUDIO_MAX_BYTES -> copy(
            playable = false,
            hiddenReason = HiddenReason.NO_LINK,
        )
        isTrial() -> copy(playable = false, hiddenReason = HiddenReason.TRIAL_CLIP)
        else -> copy(playable = true, hiddenReason = null)
    }

    fun key(): String = "$sourceId:$id"
}

/**
 * Heuristic for preview-only clips: declared duration vs. actual size is
 * suspiciously low (mp3-like < 5.5 KB/s, lossless < 20 KB/s). Tracks shorter
 * than 60 s or with unknown duration/size are never flagged.
 */
fun isTrialClip(durationMs: Long, sizeBytes: Long, format: String): Boolean {
    val seconds = durationMs / 1000L
    if (seconds < 60L || sizeBytes <= 0L) return false
    val minBps = when (format.trim().lowercase(Locale.ROOT)) {
        "flac", "wav", "ape" -> 20_000L
        else -> 5_500L
    }
    return sizeBytes < seconds * minBps
}

/** Human-readable size text used by the result table (`10.32 MB`, `512 KB`). */
fun formatSizeText(bytes: Long): String {
    if (bytes <= 0L) return ""
    return if (bytes >= 1_073_741_824L) {
        val whole = bytes / 1_073_741_824L
        val frac = (bytes * 100L / 1_073_741_824L) % 100L
        String.format(Locale.ROOT, "%d.%02d GB", whole, frac)
    } else if (bytes >= 1_048_576L) {
        val whole = bytes / 1_048_576L
        val frac = (bytes * 100L / 1_048_576L) % 100L
        String.format(Locale.ROOT, "%d.%02d MB", whole, frac)
    } else {
        "${bytes / 1024L} KB"
    }
}

/** Recognized audio extension from a URL path (ignoring query string). */
fun extFromUrl(link: String): String? {
    val lower = link.lowercase(Locale.ROOT)
    val path = lower.substringBefore('?')
    for (ext in listOf("flac", "mp3", "m4a", "ogg", "wav", "ape")) {
        if (path.endsWith(".$ext")) return ext
    }
    return null
}

/**
 * In-result filter: case-insensitive, whitespace separated AND terms, with
 * optional `歌名:` / `歌手:` / `专辑:` (or `name`/`title`/`artist`/`album`)
 * prefixes; both ASCII and full-width colons and spaces are accepted.
 */
fun onlineFilterMatches(track: OnlineTrack, query: String): Boolean {
    val trimmedQuery = query.trim()
    if (trimmedQuery.isEmpty()) return true
    val normalized = trimmedQuery.replace('\u3000', ' ')
    for (word in splitWhitespace(normalized)) {
        val one = word.trim()
        if (one.isEmpty()) continue
        var field = ""
        var value = one
        val colonIndex = one.indexOf(':').let { if (it >= 0) it else one.indexOf('：') }
        if (colonIndex > 0) {
            field = one.substring(0, colonIndex).lowercase(Locale.ROOT)
            value = one.substring(colonIndex + 1)
        }
        val common = "${track.title} ${track.artist} ${track.album}"
        val haystack = when (field) {
            "歌手", "artist" -> track.artist
            "专辑", "album" -> track.album
            "歌名", "name", "title" -> track.title
            else -> common
        }
        if (!haystack.lowercase(Locale.ROOT).contains(value.lowercase(Locale.ROOT))) return false
    }
    return true
}

private fun splitWhitespace(text: String): List<String> {
    val out = ArrayList<String>()
    var start = -1
    for (index in text.indices) {
        if (isUnicodeWhitespace(text[index])) {
            if (start >= 0) {
                out.add(text.substring(start, index))
                start = -1
            }
        } else if (start < 0) {
            start = index
        }
    }
    if (start >= 0) out.add(text.substring(start))
    return out
}

internal fun isUnicodeWhitespace(ch: Char): Boolean =
    ch.isWhitespace() || ch == '\u00A0' || ch == '\u2007' || ch == '\u202F' || ch == '\u0085'

/** Count hidden rows by reason: `(no_link, trial_clip)`. */
fun onlineHiddenCounts(tracks: List<OnlineTrack>): Pair<Int, Int> {
    var noLink = 0
    var trial = 0
    for (track in tracks) {
        if (track.playable) continue
        when (track.hiddenReason) {
            HiddenReason.TRIAL_CLIP -> trial += 1
            else -> noLink += 1
        }
    }
    return noLink to trial
}

// ---------------------------------------------------------------------------
// Configuration / plugin gateway
// ---------------------------------------------------------------------------

/** Network and plugin budgets for online search, probing and audio acquisition. */
data class OnlineTimeouts(
    val connectMs: Long = 10_000L,
    val searchMs: Long = 20_000L,
    /** Per-row resolve timeout during stage B probing. */
    val probeMs: Long = 6_000L,
    /** Total stage B time budget. */
    val probeBudgetMs: Long = 15_000L,
    /** Timeout for stream resolution at playback / download time. */
    val resolveMs: Long = 15_000L,
    /** Timeout for the small cover/audio probe request. */
    val audioProbeMs: Long = 8_000L,
    /** Timeout for the final audio download. */
    val downloadMs: Long = 120_000L,
)

/** Runtime configuration for online search, resolving and audio downloads. */
data class OnlineConfig(
    val timeouts: OnlineTimeouts = OnlineTimeouts(),
    /**
     * Escape hatch for local mock servers in tests. Production code keeps this
     * `false`, which blocks loopback, private, link-local and other non-public
     * hosts for plugin-returned audio and cover URLs.
     */
    val allowPrivateNetwork: Boolean = false,
    val userAgent: String = ONLINE_USER_AGENT,
)

/** Result of one plugin invocation envelope (mirrors `PluginCallResponse`). */
data class PluginInvocationResponse(
    val ok: Boolean,
    val dataJson: String?,
    val errorCode: String?,
    val errorMessage: String?,
)

/**
 * Host-side access to the installed plugin runtime for `online-search` calls.
 *
 * [call] must throw [OnlinePluginException.Unavailable] for missing/invalid/
 * disabled plugins and [OnlinePluginException.MissingCapability] when the
 * manifest lacks `online-search`; invocation failures (timeout/trap/envelope)
 * throw [OnlinePluginException.InvocationFailed].
 */
interface OnlinePluginGateway {
    fun isAvailable(sourceId: String): Boolean

    fun call(
        sourceId: String,
        method: String,
        paramsJson: String,
        timeoutMs: Long,
    ): PluginInvocationResponse
}

sealed class OnlinePluginException(message: String) : Exception(message) {
    class Unavailable(val sourceId: String) :
        OnlinePluginException("在线搜索插件未安装或已停用：$sourceId")

    class MissingCapability(val sourceId: String) :
        OnlinePluginException("插件 $sourceId 未声明 online-search 能力")

    class InvocationFailed(message: String) : OnlinePluginException(message)
}

// ---------------------------------------------------------------------------
// Search API models
// ---------------------------------------------------------------------------

data class OnlineSourceError(val sourceId: String, val message: String)

data class OnlineSearchResult(
    /** All rows from every source (playable and hidden), in source order. */
    val tracks: List<OnlineTrack> = emptyList(),
    val errors: List<OnlineSourceError> = emptyList(),
)

sealed class OnlineSearchEvent {
    /** One source finished stage A; rows are finalized provisionally. */
    data class SourceFinished(
        val sourceId: String,
        val rows: List<OnlineTrack>,
        val error: String?,
    ) : OnlineSearchEvent()

    /** All sources searched and probes finished. */
    data class Done(val result: OnlineSearchResult) : OnlineSearchEvent()
}

data class OnlineSearchOptions(
    val sources: List<String>,
    val query: String,
    val limit: Int,
)
