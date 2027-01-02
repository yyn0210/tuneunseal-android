package com.janeluo.tuneunseal.model

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import kotlin.math.abs

// ---------------------------------------------------------------------------
// Playback / DSP constants (desktop v0.6.1 parity)
// ---------------------------------------------------------------------------

/** No built-in update endpoint is shipped; users must configure HTTPS explicitly. */
const val DEFAULT_UPDATE_URL: String = ""

/** Update manifest schema identifier (`tuneunseal.update.v2`). */
const val UPDATE_SCHEMA: String = "tuneunseal.update.v2"

/** Equalizer band centre frequencies in Hz. */
val EQ_FREQUENCIES_HZ: List<Double> = listOf(
    31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
)
const val EQ_BAND_COUNT: Int = 10
const val EQ_GAIN_MIN_DB: Double = -12.0
const val EQ_GAIN_MAX_DB: Double = 12.0

/** Supported playback speeds; anything else falls back to [DEFAULT_PLAYBACK_SPEED]. */
val PLAYBACK_SPEEDS: List<Double> = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)
const val DEFAULT_PLAYBACK_SPEED: Double = 1.0

/** A built-in equalizer preset definition. */
data class EqPresetDef(
    val id: String,
    val label: String,
    val gainsDb: List<Double>,
)

val EQ_PRESETS: List<EqPresetDef> = listOf(
    EqPresetDef("flat", "默认", listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
    EqPresetDef("pop", "流行", listOf(1.5, 3.0, 4.0, 3.0, 1.0, -0.5, -1.0, 1.0, 2.5, 2.0)),
    EqPresetDef("rock", "摇滚", listOf(4.0, 3.5, 2.5, 0.5, -1.5, -1.0, 1.5, 3.0, 4.0, 4.0)),
    EqPresetDef("jazz", "爵士", listOf(2.5, 2.0, 1.0, 1.5, -1.0, -1.5, 0.0, 1.5, 2.5, 3.0)),
    EqPresetDef("classical", "古典", listOf(3.0, 2.5, 1.0, 0.0, -0.5, 0.0, 1.0, 2.0, 3.0, 3.5)),
    EqPresetDef("bass_boost", "低音增强", listOf(7.0, 6.0, 4.0, 5.0, 3.0, 0.0, 0.0, 0.0, 0.0, 0.0)),
    EqPresetDef("vocal", "人声", listOf(-2.0, -1.0, 0.0, 1.5, 3.0, 4.0, 4.0, 3.0, 1.5, 0.0)),
)

fun eqPreset(id: String): EqPresetDef? = EQ_PRESETS.firstOrNull { it.id == id }

fun clampEqGain(gain: Double): Double =
    if (gain.isFinite()) gain.coerceIn(EQ_GAIN_MIN_DB, EQ_GAIN_MAX_DB) else 0.0

/**
 * Normalize an equalizer gain list to exactly [EQ_BAND_COUNT] values with each
 * gain clamped to [-12, +12] dB (non-finite values become 0).
 */
fun normalizeEqGains(gains: List<Double>): List<Double> =
    List(EQ_BAND_COUNT) { index -> clampEqGain(gains.getOrElse(index) { 0.0 }) }

/** Normalize a playback speed to one of [PLAYBACK_SPEEDS], falling back to 1.0. */
fun sanitizePlaybackSpeed(speed: Double): Double {
    if (!speed.isFinite()) return DEFAULT_PLAYBACK_SPEED
    return PLAYBACK_SPEEDS.firstOrNull { abs(speed - it) < 1e-3 } ?: DEFAULT_PLAYBACK_SPEED
}

fun playbackSpeedLabel(speed: Double): String {
    val normalized = sanitizePlaybackSpeed(speed)
    return if (abs((normalized % 1.0) * 100.0) < 0.5) {
        String.format(Locale.ROOT, "%.1fx", normalized)
    } else {
        "${formatSpeed(normalized)}x"
    }
}

private fun formatSpeed(value: Double): String {
    // Rust `{speed}` prints the shortest representation (0.75, 1.25, ...).
    val asLong = value.toLong()
    return if (value == asLong.toDouble()) asLong.toString() else value.toString()
}

// ---------------------------------------------------------------------------
// Enums (serialized as snake_case strings, identical to desktop serde)
// ---------------------------------------------------------------------------

enum class PlayMode(val jsonValue: String, val label: String) {
    SEQUENTIAL("sequential", "顺序播放"),
    REPEAT_ALL("repeat_all", "列表循环"),
    REPEAT_ONE("repeat_one", "单曲循环"),
    SHUFFLE("shuffle", "随机播放");

    fun next(): PlayMode = when (this) {
        SEQUENTIAL -> REPEAT_ALL
        REPEAT_ALL -> REPEAT_ONE
        REPEAT_ONE -> SHUFFLE
        SHUFFLE -> SEQUENTIAL
    }

    companion object {
        fun fromJson(value: String): PlayMode? = entries.firstOrNull { it.jsonValue == value }
    }
}

enum class ThemeMode(val jsonValue: String, val label: String) {
    DARK("dark", "深色"),
    LIGHT("light", "浅色");

    fun toggled(): ThemeMode = if (this == DARK) LIGHT else DARK

    companion object {
        fun fromJson(value: String): ThemeMode? = entries.firstOrNull { it.jsonValue == value }
    }
}

// ---------------------------------------------------------------------------
// Online-search settings constants (schema shared with desktop; logic is M5)
// ---------------------------------------------------------------------------

const val ONLINE_LIMIT_MIN: Int = 5
const val ONLINE_LIMIT_MAX: Int = 50
const val ONLINE_LIMIT_DEFAULT: Int = 20

fun clampOnlineLimit(limit: Int): Int = limit.coerceIn(ONLINE_LIMIT_MIN, ONLINE_LIMIT_MAX)

/**
 * Trim, drop empty and deduplicate online source IDs while preserving input
 * order. Unknown/legacy IDs are kept so a later installed plugin can match.
 */
fun normalizeOnlineSourceIds(ids: List<String>): List<String> {
    val out = ArrayList<String>()
    for (raw in ids) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) continue
        if (out.none { it == trimmed }) out.add(trimmed)
    }
    return out
}

// ---------------------------------------------------------------------------
// URL / path validation
// ---------------------------------------------------------------------------

/** HTTPS-only URL validation used for update endpoints and manifests. */
fun isValidHttpsUrl(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return false
    return try {
        val uri = URI(trimmed)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty()
    } catch (_: URISyntaxException) {
        false
    }
}

/**
 * Whether [value] is an acceptable configured update endpoint: HTTPS and not
 * the removed legacy built-in host.
 */
fun isValidUpdateUrl(value: String): Boolean {
    val trimmed = value.trim()
    if (!isValidHttpsUrl(trimmed)) return false
    val host = try {
        URI(trimmed).host
    } catch (_: URISyntaxException) {
        null
    } ?: return false
    return !host.equals("updates.tuneunseal.app", ignoreCase = true)
}

/**
 * Whether [value] is a persistable SAF tree URI (`content://<authority>/tree/<docId>`).
 *
 * M5 extends `settings.download_dir` to accept SAF tree URIs for custom
 * download directories; whitespace, control characters, empty authorities,
 * missing tree IDs and path traversal segments are rejected.
 */
fun isSafTreeUri(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() || Character.isISOControl(it) }) return false
    val uri = try {
        URI(trimmed)
    } catch (_: URISyntaxException) {
        return false
    }
    if (!uri.scheme.equals("content", ignoreCase = true)) return false
    if (uri.authority.isNullOrEmpty()) return false
    if (uri.rawQuery != null || uri.rawFragment != null) return false
    val segments = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }
    if (segments.any { it == "." || it == ".." }) return false
    val treeIndex = segments.indexOf("tree")
    if (treeIndex < 0 || treeIndex + 1 >= segments.size) return false
    return segments[treeIndex + 1].isNotEmpty()
}

/**
 * Android-compatible download directory check for `settings.download_dir`:
 * accepts desktop absolute paths (POSIX absolute, Windows drive or UNC) and
 * SAF tree URIs (`content://.../tree/...`). Empty means the platform default.
 */
fun isAbsoluteDownloadDir(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty() || trimmed.contains('\u0000')) return false
    if (trimmed.startsWith("/")) return true
    if (Regex("""^[A-Za-z]:[/\\]""").containsMatchIn(trimmed)) return true
    if (trimmed.startsWith("\\")) return true
    return isSafTreeUri(trimmed)
}

// ---------------------------------------------------------------------------
// DSP / Settings
// ---------------------------------------------------------------------------

/** DSP parameters shared between settings, player engine and UI. */
data class DspSettings(
    val eqEnabled: Boolean = true,
    val eqPreset: String = "flat",
    val eqGainsDb: List<Double> = List(EQ_BAND_COUNT) { 0.0 },
    val loudnessEnabled: Boolean = false,
) {
    fun sanitized(): DspSettings {
        val gains = normalizeEqGains(eqGainsDb)
        // Recompute the displayed preset from the actual gains so external
        // edits (settings.json) or stale preset ids can never show a built-in
        // preset name whose gains do not match.
        val preset = eqPresetIdForGains(gains)
        return copy(eqGainsDb = gains, eqPreset = preset)
    }

    fun eqEffective(): Boolean = eqEnabled && eqGainsDb.any { abs(it) > 1e-6 }
}

/**
 * Persisted application settings (`settings.json`).
 *
 * Every field has a desktop-compatible default so legacy files that omit new
 * fields still load (`#[serde(default)]` on the Rust struct). JSON field names
 * are the snake_case names documented in [com.janeluo.tuneunseal.store].
 */
data class Settings(
    val theme: ThemeMode = ThemeMode.DARK,
    val volume: Double = 0.8,
    val muted: Boolean = false,
    val playMode: PlayMode = PlayMode.REPEAT_ALL,
    val eqEnabled: Boolean = true,
    val eqPreset: String = "flat",
    val eqGainsDb: List<Double> = List(EQ_BAND_COUNT) { 0.0 },
    val loudnessEnabled: Boolean = false,
    val autoCheckUpdates: Boolean = false,
    val updateUrl: String = DEFAULT_UPDATE_URL,
    val closeToTray: Boolean = true,
    val playbackSpeed: Double = DEFAULT_PLAYBACK_SPEED,
    val onlineSources: List<String> = emptyList(),
    val onlineSourcesSet: Boolean = false,
    val onlineLimit: Int = ONLINE_LIMIT_DEFAULT,
    /** Custom online-track download directory; empty selects the default. */
    val downloadDir: String = "",
    val disabledPlugins: List<String> = emptyList(),
    val legalNoticeAccepted: Boolean = false,
) {
    /**
     * Return a sanitized copy using the desktop v0.6.1 rules: volume clamped
     * to 0..1, EQ gains clamped, invalid preset -> `flat`, invalid/non-HTTPS
     * update URL cleared (disabling auto checks), playback speed normalized,
     * online limit clamped, online selection normalized, illegal download
     * directory cleared and disabled plugin IDs canonicalized.
     */
    fun sanitized(): Settings {
        val safeVolume = if (!volume.isFinite()) 0.8 else volume.coerceIn(0.0, 1.0)
        val gains = normalizeEqGains(eqGainsDb)
        val preset = if (eqPreset != "custom" && eqPreset(eqPreset) == null) "flat" else eqPreset
        val trimmedUrl = updateUrl.trim()
        val url = if (isValidUpdateUrl(trimmedUrl)) trimmedUrl else DEFAULT_UPDATE_URL
        val autoCheck = if (url.isEmpty()) false else autoCheckUpdates
        val limit = clampOnlineLimit(onlineLimit)
        val sources = if (onlineSourcesSet) normalizeOnlineSourceIds(onlineSources) else emptyList()
        val download = downloadDir.trim().let { dir ->
            if (dir.isNotEmpty() && !isAbsoluteDownloadDir(dir)) "" else dir
        }
        return copy(
            volume = safeVolume,
            eqGainsDb = gains,
            eqPreset = preset,
            updateUrl = url,
            autoCheckUpdates = autoCheck,
            playbackSpeed = sanitizePlaybackSpeed(playbackSpeed),
            onlineLimit = limit,
            onlineSources = sources,
            downloadDir = download,
            disabledPlugins = canonicalPluginIds(disabledPlugins),
        )
    }

    /** Whether an installed plugin is enabled (default: enabled). */
    fun isPluginEnabled(pluginId: String): Boolean =
        disabledPlugins.none { it == pluginId }

    /** Persist an enable/disable toggle for [pluginId] (canonicalized). */
    fun withPluginEnabled(pluginId: String, enabled: Boolean): Settings {
        val next = disabledPlugins.filter { it != pluginId }.toMutableList()
        if (!enabled) next.add(pluginId)
        return copy(disabledPlugins = canonicalPluginIds(next))
    }

    /**
     * Effective selected source IDs for [availableSources] (deterministic
     * available order). Before the user ever changes the selection
     * (`onlineSourcesSet == false`) all available sources are selected; once
     * set, an empty list means "none selected" and persists.
     */
    fun onlineSelectedSourcesFor(availableSources: List<String>): List<String> =
        if (onlineSourcesSet) {
            availableSources.filter { id -> onlineSources.any { it == id } }
        } else {
            availableSources.toList()
        }

    /** Persist a user selection (always marks the selection as explicitly set). */
    fun withOnlineSelectedSources(selected: List<String>): Settings = copy(
        onlineSources = normalizeOnlineSourceIds(selected),
        onlineSourcesSet = true,
    )

    fun isOnlineSourceSelected(sourceId: String, availableSources: List<String>): Boolean =
        onlineSelectedSourcesFor(availableSources).any { it == sourceId }

    fun toggledOnlineSource(
        sourceId: String,
        selected: Boolean,
        availableSources: List<String>,
    ): Settings {
        if (availableSources.none { it == sourceId }) return this
        val current = onlineSelectedSourcesFor(availableSources).toMutableList()
        current.removeAll { it == sourceId }
        if (selected) current.add(sourceId)
        val normalized = normalizeOnlineSourceIds(current)
            .sortedBy { id -> availableSources.indexOf(id).let { if (it < 0) Int.MAX_VALUE else it } }
        return withOnlineSelectedSources(normalized)
    }

    fun withOnlineLimit(limit: Int): Settings = copy(onlineLimit = clampOnlineLimit(limit))

    /** Persist a custom download directory (empty restores the platform default). */
    fun withDownloadDir(dir: String): Settings = copy(downloadDir = dir.trim())

    fun dsp(): DspSettings = DspSettings(eqEnabled, eqPreset, eqGainsDb, loudnessEnabled)

    fun applyDsp(dsp: DspSettings): Settings {
        val safe = dsp.sanitized()
        return copy(
            eqEnabled = safe.eqEnabled,
            eqPreset = safe.eqPreset,
            eqGainsDb = safe.eqGainsDb,
            loudnessEnabled = safe.loudnessEnabled,
        )
    }
}

/**
 * Update manifest (`tuneunseal.update.v2`).
 *
 * Model only in M1-A; validation/verification and network checks are M6.
 */
data class UpdateManifest(
    val schema: String,
    val version: String,
    val notes: String = "",
    val url: String,
    val sha256: String,
    val size: Long,
    val keyId: String,
    val signature: String,
)
