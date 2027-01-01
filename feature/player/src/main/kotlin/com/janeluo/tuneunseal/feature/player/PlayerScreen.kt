package com.janeluo.tuneunseal.feature.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.CoverArt
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorBanner
import com.janeluo.tuneunseal.designsystem.component.LocalReduceMotion
import com.janeluo.tuneunseal.designsystem.component.PlaybackErrorCard
import com.janeluo.tuneunseal.designsystem.component.PlaybackSlider
import com.janeluo.tuneunseal.designsystem.component.SleepTimerSheet
import com.janeluo.tuneunseal.designsystem.component.SpeedPickerSheet
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.formatSleepRemaining
import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.playbackSpeedLabel
import com.janeluo.tuneunseal.playback.dsp.SPECTRUM_BANDS
import com.janeluo.tuneunseal.playback.PlaybackInterruption
import com.janeluo.tuneunseal.playback.PlaybackSnapshot
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Full-screen player page; driven entirely by [PlaybackSnapshot] and callbacks. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    snapshot: PlaybackSnapshot,
    track: TrackUiModel?,
    onBack: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenMore: () -> Unit,
    onGoLibrary: () -> Unit,
    onToggleFavorite: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onCycleMode: () -> Unit,
    onSeek: (Long) -> Unit,
    onRetry: () -> Unit,
    onRemoveCurrent: () -> Unit,
    onDismissInterruption: () -> Unit,
    onSetSpeed: (Double) -> Unit,
    onSetSleepMinutes: (Int) -> Unit,
    onSetSleepAfterCurrent: () -> Unit,
    onClearSleepTimer: () -> Unit,
    spectrumFlow: StateFlow<FloatArray> = MutableStateFlow(FloatArray(SPECTRUM_BANDS)),
    onSpectrumVisibilityChanged: (Boolean) -> Unit = {},
    onOpenLyrics: () -> Unit,
    onOpenEqualizer: () -> Unit,
) {
    val current = snapshot.current
    var showSpeedSheet by rememberSaveable { mutableStateOf(false) }
    var showSleepSheet by rememberSaveable { mutableStateOf(false) }
    val reduceMotion = LocalReduceMotion.current
    val spectrum by spectrumFlow.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> onSpectrumVisibilityChanged(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> onSpectrumVisibilityChanged(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onSpectrumVisibilityChanged(
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        )
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onSpectrumVisibilityChanged(false)
        }
    }
    val lyricsEntryCd = stringResource(R.string.player_lyrics_entry)
    val equalizerEntryCd = stringResource(R.string.player_equalizer_entry)

    Scaffold(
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
                title = { Text(stringResource(R.string.player_title)) },
                actions = {
                    if (current != null) {
                        IconButton(onClick = onOpenMore, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.action_more),
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (current == null && snapshot.queue.isEmpty()) {
                EmptyState(
                    icon = Icons.Rounded.MusicNote,
                    title = stringResource(R.string.player_empty_title),
                    description = stringResource(R.string.player_empty_desc),
                    primaryLabel = stringResource(R.string.action_go_library),
                    onPrimary = onGoLibrary,
                    modifier = Modifier.align(Alignment.Center),
                )
                return@Box
            }
            if (current == null) return@Box

            val pagePadding = pageHorizontalPadding()
            val title = track?.title?.takeIf { it.isNotBlank() }
                ?: current.title.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.unknown_title)
            val artist = (track?.artist ?: current.artist).ifBlank {
                stringResource(R.string.unknown_artist)
            }
            val album = (track?.album ?: current.album).ifBlank {
                stringResource(R.string.unknown_album)
            }
            val modeLabel = playModeLabel(snapshot.mode)
            val modeIcon = playModeIcon(snapshot.mode)
            val speed = snapshot.speed
            val sleeping = snapshot.sleepRemainingMs != null || snapshot.sleepAfterCurrent

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val wide = maxWidth >= 600.dp
                val coverSize = if (wide) {
                    minOf((maxWidth - 96.dp) / 2, 320.dp).coerceAtLeast(120.dp)
                } else {
                    minOf(maxWidth - 64.dp, 320.dp).coerceAtLeast(120.dp)
                }

                CenteredContent(
                    maxWidth = if (wide) 840.dp else 640.dp,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = pagePadding, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        snapshot.lastError?.let { error ->
                            val copy = playbackErrorCopy(error)
                            PlaybackErrorCard(
                                title = stringResource(copy.titleRes),
                                message = stringResource(copy.descRes),
                                retryLabel = stringResource(R.string.action_retry),
                                onRetry = onRetry,
                                removeLabel = stringResource(R.string.action_remove_from_queue),
                                onRemove = onRemoveCurrent,
                            )
                        }
                        snapshot.interruption?.let { interruption ->
                            ErrorBanner(
                                message = interruptionText(interruption),
                                warning = true,
                                actionLabel = stringResource(R.string.action_close),
                                onAction = onDismissInterruption,
                            )
                        }

                        @Composable
                        fun CoverAndInfo() {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                CoverArt(
                                    seed = current.id,
                                    size = coverSize,
                                    shape = RoundedCornerShape(16.dp),
                                )
                                Spacer(Modifier.height(16.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.titleLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = stringResource(R.string.player_artist_album, artist, album),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    val favorite = track?.isFavorite == true
                                    IconButton(
                                        onClick = onToggleFavorite,
                                        enabled = track != null,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (favorite) {
                                                Icons.Rounded.Favorite
                                            } else {
                                                Icons.Rounded.FavoriteBorder
                                            },
                                            contentDescription = stringResource(
                                                if (favorite) {
                                                    R.string.action_unfavorite
                                                } else {
                                                    R.string.action_favorite
                                                },
                                            ),
                                            tint = if (favorite) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        @Composable
                        fun ProgressAndControls() {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Crossfade(
                                    targetState = snapshot.isBuffering,
                                    animationSpec = if (reduceMotion) snap() else tween(150),
                                    label = "player-buffering",
                                ) { buffering ->
                                    if (buffering) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                        ) {
                                            LinearProgressIndicator(
                                                modifier = Modifier
                                                    .width(120.dp)
                                                    .height(3.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = stringResource(R.string.mini_subtitle_buffering),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                                PlaybackSlider(
                                    positionMs = snapshot.positionMs,
                                    durationMs = snapshot.durationMs,
                                    enabled = !snapshot.isBuffering,
                                    onSeekCommit = onSeek,
                                    showBuffering = false,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = onPrevious,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.SkipPrevious,
                                            contentDescription = stringResource(R.string.player_previous),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    FilledIconButton(
                                        onClick = onTogglePlayPause,
                                        modifier = Modifier.size(56.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (snapshot.isPlaying) {
                                                Icons.Rounded.Pause
                                            } else {
                                                Icons.Rounded.PlayArrow
                                            },
                                            contentDescription = stringResource(
                                                if (snapshot.isPlaying) {
                                                    R.string.player_pause
                                                } else {
                                                    R.string.player_play
                                                },
                                            ),
                                            modifier = Modifier.size(32.dp),
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    IconButton(
                                        onClick = onNext,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.SkipNext,
                                            contentDescription = stringResource(R.string.player_next),
                                        )
                                    }
                                }
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(
                                        8.dp,
                                        Alignment.CenterHorizontally,
                                    ),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    val modeCd = stringResource(R.string.player_mode_cd, modeLabel)
                                    OutlinedButton(
                                        onClick = onCycleMode,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics {
                                                contentDescription = modeCd
                                                stateDescription = modeLabel
                                            },
                                    ) {
                                        Icon(
                                            imageVector = modeIcon,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(modeLabel)
                                    }
                                    val speedCd = stringResource(
                                        R.string.player_speed_cd,
                                        playbackSpeedLabel(speed),
                                    )
                                    OutlinedButton(
                                        onClick = { showSpeedSheet = true },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = speedCd },
                                    ) {
                                        Text(playbackSpeedLabel(speed))
                                    }
                                    val sleepRemaining = snapshot.sleepRemainingMs
                                    val sleepLabel = when {
                                        sleepRemaining != null ->
                                            formatSleepRemaining(sleepRemaining)
                                        snapshot.sleepAfterCurrent ->
                                            stringResource(R.string.sleep_option_after_current)
                                        else -> stringResource(R.string.player_sleep_timer)
                                    }
                                    val sleepCd = when {
                                        sleepRemaining != null -> stringResource(
                                            R.string.player_sleep_cd_remaining,
                                            formatSleepRemaining(sleepRemaining),
                                        )
                                        snapshot.sleepAfterCurrent ->
                                            stringResource(R.string.player_sleep_cd_after_current)
                                        else -> stringResource(R.string.player_sleep_timer)
                                    }
                                    OutlinedButton(
                                        onClick = { showSleepSheet = true },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics {
                                                contentDescription = sleepCd
                                                if (sleeping) stateDescription = sleepLabel
                                            },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Timer,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(sleepLabel)
                                    }
                                    val queueCd = stringResource(
                                        R.string.player_queue_entry,
                                        snapshot.queueLen,
                                    )
                                    OutlinedButton(
                                        onClick = onOpenQueue,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = queueCd },
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(queueCd)
                                    }
                                    OutlinedButton(
                                        onClick = onOpenLyrics,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = lyricsEntryCd },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Lyrics,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(lyricsEntryCd)
                                    }
                                    OutlinedButton(
                                        onClick = onOpenEqualizer,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .semantics { contentDescription = equalizerEntryCd },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Equalizer,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(equalizerEntryCd)
                                    }
                                }
                                SpectrumPanel(spectrum = spectrum)
                            }
                        }

                        if (wide) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(32.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    CoverAndInfo()
                                }
                                Box(modifier = Modifier.weight(1f)) {
                                    ProgressAndControls()
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                CoverAndInfo()
                                ProgressAndControls()
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    if (showSpeedSheet) {
        SpeedPickerSheet(
            currentSpeed = snapshot.speed,
            onSelect = { speed ->
                showSpeedSheet = false
                onSetSpeed(speed)
            },
            onDismiss = { showSpeedSheet = false },
        )
    }
    if (showSleepSheet) {
        SleepTimerSheet(
            remainingMs = snapshot.sleepRemainingMs,
            afterCurrent = snapshot.sleepAfterCurrent,
            onSelectMinutes = { minutes ->
                showSleepSheet = false
                onSetSleepMinutes(minutes)
            },
            onSelectAfterCurrent = {
                showSleepSheet = false
                onSetSleepAfterCurrent()
            },
            onClear = {
                showSleepSheet = false
                onClearSleepTimer()
            },
            onDismiss = { showSleepSheet = false },
        )
    }
}

@Composable
private fun SpectrumPanel(
    spectrum: FloatArray,
    modifier: Modifier = Modifier,
) {
    val barColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val description = stringResource(R.string.player_spectrum_cd)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = description
            },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(
                text = stringResource(R.string.player_spectrum_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                val bands = SPECTRUM_BANDS
                val gap = size.width * 0.01f
                val barWidth = ((size.width - gap * (bands - 1)) / bands).coerceAtLeast(1f)
                val radius = CornerRadius(barWidth * 0.35f, barWidth * 0.35f)
                for (i in 0 until bands) {
                    val x = i * (barWidth + gap)
                    drawRoundRect(
                        color = trackColor,
                        topLeft = Offset(x, 0f),
                        size = Size(barWidth, size.height),
                        cornerRadius = radius,
                    )
                    val raw = spectrum.getOrElse(i) { 0f }.coerceIn(0f, 1f)
                    val magnitude = kotlin.math.sqrt(raw)
                    val barHeight = (size.height * magnitude).coerceAtLeast(if (raw > 0f) 2f else 0f)
                    if (barHeight > 0f) {
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(x, size.height - barHeight),
                            size = Size(barWidth, barHeight),
                            cornerRadius = radius,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun playModeLabel(mode: PlayMode): String = when (mode) {
    PlayMode.SEQUENTIAL -> stringResource(R.string.play_mode_sequential)
    PlayMode.REPEAT_ALL -> stringResource(R.string.play_mode_repeat_all)
    PlayMode.REPEAT_ONE -> stringResource(R.string.play_mode_repeat_one)
    PlayMode.SHUFFLE -> stringResource(R.string.play_mode_shuffle)
}

private fun playModeIcon(mode: PlayMode): ImageVector = when (mode) {
    PlayMode.SEQUENTIAL -> Icons.Rounded.FormatListNumbered
    PlayMode.REPEAT_ALL -> Icons.Rounded.Repeat
    PlayMode.REPEAT_ONE -> Icons.Rounded.RepeatOne
    PlayMode.SHUFFLE -> Icons.Rounded.Shuffle
}

@Composable
private fun interruptionText(interruption: PlaybackInterruption): String = when (interruption) {
    PlaybackInterruption.FOCUS_LOSS -> stringResource(R.string.interruption_focus_loss)
    PlaybackInterruption.FOCUS_LOSS_TRANSIENT -> stringResource(R.string.interruption_focus_transient)
    PlaybackInterruption.HEADPHONE_DISCONNECTED -> stringResource(R.string.interruption_headphones)
    PlaybackInterruption.FOCUS_DENIED -> stringResource(R.string.interruption_focus_denied)
}
