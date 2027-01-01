package com.janeluo.tuneunseal.feature.equalizer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.InfoBanner
import com.janeluo.tuneunseal.designsystem.component.SettingsRow
import com.janeluo.tuneunseal.designsystem.component.SettingsSection
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.theme.TabularNumberStyle
import com.janeluo.tuneunseal.model.CUSTOM_EQ_PRESET
import com.janeluo.tuneunseal.model.DspSettings
import com.janeluo.tuneunseal.model.EQ_BAND_COUNT
import com.janeluo.tuneunseal.model.EQ_FREQUENCIES_HZ
import com.janeluo.tuneunseal.model.EQ_GAIN_MAX_DB
import com.janeluo.tuneunseal.model.EQ_GAIN_MIN_DB
import com.janeluo.tuneunseal.model.EQ_PRESETS
import com.janeluo.tuneunseal.model.defaultDspSettings
import com.janeluo.tuneunseal.model.eqFrequencyLabel
import com.janeluo.tuneunseal.model.formatEqGainDb
import com.janeluo.tuneunseal.model.isCustomPreset
import kotlin.math.abs
import kotlin.math.roundToInt

/** Snaps an arbitrary gain to the 0.5 dB grid within -12..+12 dB. */
internal fun quantizeEqGain(value: Double): Double {
    if (!value.isFinite()) return 0.0
    val clamped = value.coerceIn(EQ_GAIN_MIN_DB, EQ_GAIN_MAX_DB)
    return (clamped * 2.0).roundToInt() / 2.0
}

/**
 * M3 equalizer & effects page.
 *
 * - Master equalizer switch and loudness levelling switch.
 * - 7 built-in presets (plus a static "custom" indicator when the gains do
 *   not match any preset).
 * - 10 vertical sliders (31 Hz–16 kHz, -12..+12 dB, 0.5 dB steps). Tapping a
 *   gain value opens a numeric dialog for exact entry; dragging changes it
 *   live.
 * - Every change is applied to playback immediately and persisted by the
 *   controller (the page itself is stateless).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EqualizerScreen(
    dsp: DspSettings,
    onBack: () -> Unit,
    onSetEqEnabled: (Boolean) -> Unit,
    onSelectPreset: (String) -> Unit,
    onSetBandGain: (Int, Double) -> Unit,
    onSetLoudnessEnabled: (Boolean) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var editingBand by rememberSaveable { mutableStateOf<Int?>(null) }
    val pagePadding = pageHorizontalPadding()
    val resetCd = stringResource(R.string.eq_reset_cd)
    val isDefault = dsp == defaultDspSettings()

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                title = { Text(stringResource(R.string.equalizer_title)) },
                actions = {
                    TextButton(
                        onClick = onReset,
                        enabled = !isDefault,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = resetCd },
                    ) {
                        Text(stringResource(R.string.eq_reset))
                    }
                },
            )
        },
    ) { padding ->
        CenteredContent(
            maxWidth = 840.dp,
            modifier = Modifier.padding(padding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = pagePadding, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                InfoBanner(message = stringResource(R.string.eq_live_hint))

                SettingsSection(title = stringResource(R.string.settings_section_sound)) {
                    SettingsRow(
                        title = stringResource(R.string.eq_master_title),
                        supporting = stringResource(R.string.eq_master_desc),
                        trailing = {
                            Switch(
                                checked = dsp.eqEnabled,
                                onCheckedChange = onSetEqEnabled,
                            )
                        },
                    )
                    HorizontalDivider()
                    SettingsRow(
                        title = stringResource(R.string.eq_loudness_title),
                        supporting = stringResource(R.string.eq_loudness_desc),
                        trailing = {
                            Switch(
                                checked = dsp.loudnessEnabled,
                                onCheckedChange = onSetLoudnessEnabled,
                            )
                        },
                    )
                }

                SettingsSection(title = stringResource(R.string.eq_presets_title)) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        EQ_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = dsp.eqPreset == preset.id,
                                onClick = { onSelectPreset(preset.id) },
                                label = { Text(eqPresetLabel(preset.id)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                        // The Custom chip is always composed (transparent and hidden from
                        // accessibility when a preset matches) so switching flat/custom during a
                        // slider drag never adds a FlowRow item or shifts the sliders under the
                        // finger.
                        val isCustom = dsp.isCustomPreset()
                        val customModifier = if (isCustom) {
                            Modifier
                        } else {
                            Modifier.clearAndSetSemantics {}
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isCustom) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                Color.Transparent
                            },
                            contentColor = if (isCustom) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                Color.Transparent
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isCustom) MaterialTheme.colorScheme.primary else Color.Transparent,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .then(customModifier),
                        ) {
                            Text(
                                text = stringResource(R.string.eq_preset_custom),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isCustom) Color.Unspecified else Color.Transparent,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }

                SettingsSection(title = stringResource(R.string.eq_bands_title)) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.eq_bands_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                        ) {
                            for (index in 0 until EQ_BAND_COUNT) {
                                val gain = dsp.eqGainsDb.getOrElse(index) { 0.0 }
                                EqualizerBandColumn(
                                    index = index,
                                    gainDb = gain,
                                    onSetBandGain = onSetBandGain,
                                    onEditRequested = { editingBand = index },
                                )
                            }
                        }
                        // Custom hint lives below the sliders so appearing/disappearing never
                        // shifts the drag targets.
                        if (dsp.isCustomPreset()) {
                            Text(
                                text = stringResource(R.string.eq_preset_custom_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.eq_band_scale_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }

    val band = editingBand
    if (band != null && band in 0 until EQ_BAND_COUNT) {
        EqualizerGainDialog(
            index = band,
            currentGainDb = dsp.eqGainsDb.getOrElse(band) { 0.0 },
            onApply = { value ->
                onSetBandGain(band, quantizeEqGain(value))
                editingBand = null
            },
            onDismiss = { editingBand = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqualizerBandColumn(
    index: Int,
    gainDb: Double,
    onSetBandGain: (Int, Double) -> Unit,
    onEditRequested: () -> Unit,
) {
    val frequencyLabel = eqFrequencyLabel(EQ_FREQUENCIES_HZ[index])
    val gainLabel = stringResource(R.string.eq_band_gain_value, formatEqGainDb(gainDb))
    val sliderCd = stringResource(R.string.eq_band_slider_cd, frequencyLabel)
    val editCd = stringResource(
        R.string.eq_band_edit_cd,
        frequencyLabel,
        formatEqGainDb(gainDb),
    )
    val sliderColors = SliderDefaults.colors()
    val activeColor = sliderColors.activeTrackColor
    val trackColor = sliderColors.inactiveTrackColor
    val thumbColor = sliderColors.thumbColor
    val density = LocalDensity.current
    val verticalPaddingPx = with(density) { 12.dp.toPx() }
    var heightPx by remember { mutableFloatStateOf(0f) }
    val updateFromY: (Float) -> Unit = { y ->
        if (heightPx > verticalPaddingPx * 2f) {
            val usable = heightPx - verticalPaddingPx * 2f
            val fraction = (1f - (y - verticalPaddingPx) / usable).coerceIn(0f, 1f)
            val raw = EQ_GAIN_MIN_DB + fraction.toDouble() * (EQ_GAIN_MAX_DB - EQ_GAIN_MIN_DB)
            onSetBandGain(index, quantizeEqGain(raw))
        }
    }
    Column(
        modifier = Modifier.width(52.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TextButton(
            onClick = onEditRequested,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .semantics { contentDescription = editCd },
        ) {
            Text(
                text = formatEqGainDb(gainDb),
                style = TabularNumberStyle,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(164.dp)
                .onSizeChanged { heightPx = it.height.toFloat() }
                .pointerInput(index, heightPx, verticalPaddingPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        updateFromY(down.position.y)
                        down.consume()
                        drag(down.id) { change ->
                            updateFromY(change.position.y)
                            change.consume()
                        }
                    }
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = sliderCd
                    stateDescription = gainLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = gainDb.toFloat(),
                        range = EQ_GAIN_MIN_DB.toFloat()..EQ_GAIN_MAX_DB.toFloat(),
                        steps = 47,
                    )
                    setProgress { value ->
                        onSetBandGain(index, quantizeEqGain(value.toDouble()))
                        true
                    }
                }
                .focusable(),
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val top = verticalPaddingPx
                val bottom = size.height - verticalPaddingPx
                val usable = bottom - top
                val fraction = ((gainDb - EQ_GAIN_MIN_DB) / (EQ_GAIN_MAX_DB - EQ_GAIN_MIN_DB))
                    .toFloat()
                    .coerceIn(0f, 1f)
                val thumbY = bottom - usable * fraction
                val trackWidth = 6.dp.toPx()
                drawLine(
                    color = trackColor,
                    start = Offset(cx, top),
                    end = Offset(cx, bottom),
                    strokeWidth = trackWidth,
                    cap = StrokeCap.Round,
                )
                if (thumbY < bottom) {
                    drawLine(
                        color = activeColor,
                        start = Offset(cx, thumbY),
                        end = Offset(cx, bottom),
                        strokeWidth = trackWidth,
                        cap = StrokeCap.Round,
                    )
                }
                // Subtle 0 dB reference tick on the track edge.
                val zeroY = bottom - usable * 0.5f
                drawLine(
                    color = trackColor,
                    start = Offset(cx + trackWidth * 1.4f, zeroY),
                    end = Offset(cx + trackWidth * 2.4f, zeroY),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawCircle(
                    color = thumbColor,
                    radius = 9.dp.toPx(),
                    center = Offset(cx, thumbY),
                )
            }
        }
        Text(
            text = stringResource(R.string.eq_band_freq, frequencyLabel),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun EqualizerGainDialog(
    index: Int,
    currentGainDb: Double,
    onApply: (Double) -> Unit,
    onDismiss: () -> Unit,
) {
    val frequencyLabel = eqFrequencyLabel(EQ_FREQUENCIES_HZ[index])
    var text by remember(index) {
        mutableStateOf(String.format(java.util.Locale.ROOT, "%.1f", currentGainDb.coerceIn(EQ_GAIN_MIN_DB, EQ_GAIN_MAX_DB)))
    }
    val parsed = text.trim().toDoubleOrNull()
    val valid = parsed != null && parsed.isFinite() &&
        parsed >= EQ_GAIN_MIN_DB - 1.0e-9 && parsed <= EQ_GAIN_MAX_DB + 1.0e-9
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.eq_gain_dialog_title, frequencyLabel)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    isError = !valid,
                    label = { Text(stringResource(R.string.eq_gain_dialog_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    supportingText = {
                        if (!valid) {
                            Text(stringResource(R.string.eq_gain_dialog_invalid))
                        } else {
                            Text(stringResource(R.string.eq_band_scale_hint))
                        }
                    },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { if (parsed != null) onApply(parsed) },
                enabled = valid,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.eq_dialog_apply))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.eq_dialog_cancel))
            }
        },
    )
}

@Composable
private fun eqPresetLabel(id: String): String = stringResource(
    when (id) {
        "flat" -> R.string.eq_preset_flat
        "pop" -> R.string.eq_preset_pop
        "rock" -> R.string.eq_preset_rock
        "jazz" -> R.string.eq_preset_jazz
        "classical" -> R.string.eq_preset_classical
        "bass_boost" -> R.string.eq_preset_bass_boost
        "vocal" -> R.string.eq_preset_vocal
        CUSTOM_EQ_PRESET -> R.string.eq_preset_custom
        else -> R.string.eq_preset_custom
    },
)
