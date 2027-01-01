package com.janeluo.tuneunseal.model

import java.util.Locale
import kotlin.math.abs

/**
 * Pure equalizer UI/business rules shared by the ViewModel, the equalizer page
 * and JVM tests. All transforms return a sanitized [DspSettings].
 */

/** Toggle the master equalizer switch without touching preset/gains. */
fun DspSettings.withEqEnabled(enabled: Boolean): DspSettings =
    copy(eqEnabled = enabled).sanitized()

/** Select a built-in preset (unknown ids are ignored). */
fun DspSettings.withEqPreset(presetId: String): DspSettings {
    val preset = eqPreset(presetId) ?: return sanitized()
    return copy(eqPreset = preset.id, eqGainsDb = preset.gainsDb).sanitized()
}

/**
 * Change one band gain. The displayed preset becomes `custom` unless the
 * resulting gain table exactly matches a built-in preset.
 */
fun DspSettings.withEqBandGain(index: Int, gainDb: Double): DspSettings {
    if (index !in 0 until EQ_BAND_COUNT) return sanitized()
    val current = normalizeEqGains(eqGainsDb)
    val gains = current.toMutableList()
    gains[index] = clampEqGain(gainDb)
    val matching = EQ_PRESETS.firstOrNull { preset ->
        preset.gainsDb.indices.all { i -> abs(preset.gainsDb[i] - gains[i]) < 1.0e-9 }
    }
    return copy(
        eqPreset = matching?.id ?: CUSTOM_EQ_PRESET,
        eqGainsDb = gains,
    ).sanitized()
}

/** Toggle loudness levelling without touching the EQ settings. */
fun DspSettings.withLoudnessEnabled(enabled: Boolean): DspSettings =
    copy(loudnessEnabled = enabled).sanitized()

/** Preset id displayed when the gains do not match any built-in preset. */
const val CUSTOM_EQ_PRESET: String = "custom"

/** Default DSP state: EQ enabled, flat gains, loudness off (bit-exact bypass). */
fun defaultDspSettings(): DspSettings = DspSettings()

/** Reset all DSP controls (EQ gains/preset, master switch, loudness) to defaults. */
fun DspSettings.resetToDefaults(): DspSettings = defaultDspSettings()

/** Whether the current gains match the selected non-custom preset. */
fun DspSettings.isCustomPreset(): Boolean = eqPreset == CUSTOM_EQ_PRESET

/** Short frequency label for the 10 EQ bands: `31`, `125`, `1k`, `16k`. */
fun eqFrequencyLabel(frequencyHz: Double): String {
    if (!frequencyHz.isFinite() || frequencyHz <= 0.0) return "0"
    return if (frequencyHz >= 1000.0) {
        val khz = frequencyHz / 1000.0
        if (abs(khz - Math.rint(khz)) < 1.0e-9) {
            "${khz.toLong()}k"
        } else {
            String.format(Locale.ROOT, "%.1fk", khz)
        }
    } else {
        frequencyHz.toLong().toString()
    }
}

/** Signed dB label with one decimal: `+3.0`, `-1.5`, `0.0`. */
fun formatEqGainDb(gainDb: Double): String {
    val safe = clampEqGain(gainDb)
    if (abs(safe) < 0.05) return "0.0"
    val sign = if (safe > 0.0) "+" else ""
    return sign + String.format(Locale.ROOT, "%.1f", safe)
}

/**
 * Preset id derived from the gain table: the matching built-in preset id, or
 * [CUSTOM_EQ_PRESET] when the ten gains do not match any built-in preset.
 */
internal fun eqPresetIdForGains(gains: List<Double>): String {
    val normalized = normalizeEqGains(gains)
    val matching = EQ_PRESETS.firstOrNull { preset ->
        preset.gainsDb.indices.all { i -> abs(preset.gainsDb[i] - normalized[i]) < 1.0e-9 }
    }
    return matching?.id ?: CUSTOM_EQ_PRESET
}
