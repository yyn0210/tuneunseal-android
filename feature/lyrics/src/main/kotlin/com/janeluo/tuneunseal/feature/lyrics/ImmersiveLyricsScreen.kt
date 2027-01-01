package com.janeluo.tuneunseal.feature.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorState
import com.janeluo.tuneunseal.designsystem.component.LoadingState
import com.janeluo.tuneunseal.designsystem.component.PlaybackSlider
import com.janeluo.tuneunseal.designsystem.model.LyricsSourceUi
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealLyricTypography
import com.janeluo.tuneunseal.model.LYRIC_OFFSET_MAX_MS
import com.janeluo.tuneunseal.model.LYRIC_OFFSET_MIN_MS
import com.janeluo.tuneunseal.model.LYRIC_OFFSET_STEP_MS
import com.janeluo.tuneunseal.model.LyricLineEmphasis
import com.janeluo.tuneunseal.model.Lyrics
import com.janeluo.tuneunseal.model.formatLyricOffsetSeconds
import com.janeluo.tuneunseal.model.lyricLineEmphasis
import com.janeluo.tuneunseal.model.lyricScrollTargetIndex
import com.janeluo.tuneunseal.model.lyricSeekTarget
import com.janeluo.tuneunseal.playback.PlaybackSnapshot

/** UI state of the lyrics for the current track (M3 LY-01/02/03). */
sealed interface LyricsUiState {
    data object NoTrack : LyricsUiState
    data class Loading(val trackId: String) : LyricsUiState
    data class Ready(
        val trackId: String,
        val lyrics: Lyrics,
        val source: LyricsSourceUi = LyricsSourceUi.NONE,
    ) : LyricsUiState

    data class NoLyrics(
        val trackId: String,
        val source: LyricsSourceUi = LyricsSourceUi.NONE,
    ) : LyricsUiState

    data class Error(val trackId: String) : LyricsUiState
}

/**
 * Full-screen immersive lyrics page.
 *
 * - The current line is emphasized and auto-centered; adjacent lines fade out
 *   with distance. Tapping any line seeks to the position where that line is
 *   active under the current offset.
 * - Per-track offset controls step by ±0.5 s within ±10 s and can be reset.
 * - Bottom transport mirrors the player (previous / play-pause / next +
 *   seek bar) so the page can be used without leaving it.
 * - Loading, error (with retry), no-lyrics and no-track states are explicit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImmersiveLyricsScreen(
    snapshot: PlaybackSnapshot,
    trackTitle: String,
    trackArtist: String,
    lyrics: LyricsUiState,
    offsetMs: Long,
    onBack: () -> Unit,
    onSeekLine: (Long) -> Unit,
    onStepOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onRetryLyrics: () -> Unit,
    onPrevious: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current = snapshot.current
    val currentId = current?.id
    val effective: LyricsUiState = when {
        currentId == null -> LyricsUiState.NoTrack
        lyrics is LyricsUiState.Ready && lyrics.trackId == currentId -> lyrics
        lyrics is LyricsUiState.NoLyrics && lyrics.trackId == currentId -> lyrics
        lyrics is LyricsUiState.Error && lyrics.trackId == currentId -> lyrics
        else -> LyricsUiState.Loading(currentId)
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = trackTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (trackArtist.isNotBlank()) {
                            Text(
                                text = trackArtist,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (current != null) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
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
                            Spacer(Modifier.size(12.dp))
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
                            Spacer(Modifier.size(12.dp))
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
                    }
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (effective) {
                LyricsUiState.NoTrack -> EmptyState(
                    icon = Icons.Rounded.Lyrics,
                    title = stringResource(R.string.lyrics_no_track_title),
                    description = stringResource(R.string.lyrics_no_track_desc),
                    modifier = Modifier.align(Alignment.Center),
                    primaryLabel = stringResource(R.string.action_back),
                    onPrimary = onBack,
                )

                is LyricsUiState.Loading -> LoadingState(
                    message = stringResource(R.string.lyrics_loading),
                    modifier = Modifier.align(Alignment.Center),
                )

                is LyricsUiState.Error -> ErrorState(
                    title = stringResource(R.string.lyrics_error_title),
                    description = stringResource(R.string.lyrics_error_desc),
                    retryLabel = stringResource(R.string.action_retry),
                    onRetry = onRetryLyrics,
                    modifier = Modifier.align(Alignment.Center),
                )

                is LyricsUiState.NoLyrics -> EmptyState(
                    icon = Icons.Rounded.Lyrics,
                    title = stringResource(R.string.lyrics_empty_title),
                    description = stringResource(R.string.lyrics_empty_desc),
                    modifier = Modifier.align(Alignment.Center),
                )

                is LyricsUiState.Ready -> ReadyLyricsContent(
                    lyrics = effective.lyrics,
                    source = effective.source,
                    positionMs = snapshot.positionMs,
                    offsetMs = offsetMs,
                    onSeekLine = onSeekLine,
                    onStepOffset = onStepOffset,
                    onResetOffset = onResetOffset,
                )
            }
        }
    }
}

@Composable
private fun ReadyLyricsContent(
    lyrics: Lyrics,
    source: LyricsSourceUi,
    positionMs: Long,
    offsetMs: Long,
    onSeekLine: (Long) -> Unit,
    onStepOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth(),
            ) {
                LyricsOffsetBar(
                    offsetMs = offsetMs,
                    source = source,
                    onStepOffset = onStepOffset,
                    onResetOffset = onResetOffset,
                )
            }
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            val listState = rememberLazyListState()
            val activeRaw = lyrics.activeLineAtWithOffset(positionMs, offsetMs)
            val activeIndex = lyricScrollTargetIndex(activeRaw, lyrics.lines.size)
            val topPadding = maxHeight * 0.34f

            LaunchedEffect(lyrics, activeIndex) {
                if (activeIndex != null) {
                    listState.animateScrollToItem(activeIndex, scrollOffset = 0)
                }
            }

            CenteredContent(maxWidth = 840.dp, modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(
                        start = 24.dp,
                        end = 24.dp,
                        top = topPadding,
                        bottom = 64.dp,
                    ),
                ) {
                    itemsIndexed(lyrics.lines, key = { index, line -> "$index:${line.timestampMs}" }) { index, line ->
                        val emphasis = lyricLineEmphasis(index, activeIndex)
                        val style = when (emphasis) {
                            LyricLineEmphasis.ACTIVE -> TuneUnsealLyricTypography.lyricActive
                            else -> TuneUnsealLyricTypography.lyricLine
                        }
                        val color = when (emphasis) {
                            LyricLineEmphasis.ACTIVE -> MaterialTheme.colorScheme.onSurface
                            LyricLineEmphasis.ADJACENT -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f)
                            LyricLineEmphasis.DISTANT -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        }
                        val seekLabel = stringResource(R.string.lyrics_seek_line_cd)
                        Text(
                            text = line.text,
                            style = style,
                            color = color,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClickLabel = seekLabel) {
                                    onSeekLine(lyricSeekTarget(line.timestampMs, offsetMs))
                                }
                                .padding(vertical = if (emphasis == LyricLineEmphasis.ACTIVE) 12.dp else 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsOffsetBar(
    offsetMs: Long,
    source: LyricsSourceUi,
    onStepOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
) {
    val offsetText = formatLyricOffsetSeconds(offsetMs)
    val offsetCd = stringResource(R.string.lyrics_offset_cd, offsetText)
    val minusCd = stringResource(R.string.lyrics_offset_minus_cd)
    val plusCd = stringResource(R.string.lyrics_offset_plus_cd)
    val resetCd = stringResource(R.string.lyrics_offset_reset_cd)
    val sourceLabel = when (source) {
        LyricsSourceUi.EMBEDDED -> stringResource(R.string.lyrics_source_embedded)
        LyricsSourceUi.SIDECAR_LRC -> stringResource(R.string.lyrics_source_sidecar)
        LyricsSourceUi.NONE -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.lyrics_offset_label),
                style = TuneUnsealLyricTypography.lyricOffset,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(
                onClick = { onStepOffset(-LYRIC_OFFSET_STEP_MS) },
                enabled = offsetMs > LYRIC_OFFSET_MIN_MS,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = minusCd },
            ) {
                Icon(imageVector = Icons.Rounded.Remove, contentDescription = null)
            }
            Text(
                text = offsetText,
                style = TuneUnsealLyricTypography.lyricOffset,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(min = 64.dp)
                    .semantics { contentDescription = offsetCd },
            )
            IconButton(
                onClick = { onStepOffset(LYRIC_OFFSET_STEP_MS) },
                enabled = offsetMs < LYRIC_OFFSET_MAX_MS,
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = plusCd },
            ) {
                Icon(imageVector = Icons.Rounded.Add, contentDescription = null)
            }
            TextButton(
                onClick = onResetOffset,
                enabled = offsetMs != 0L,
                modifier = Modifier
                    .height(48.dp)
                    .semantics { contentDescription = resetCd },
            ) {
                Text(stringResource(R.string.lyrics_offset_reset))
            }
        }
        Text(
            text = listOfNotNull(sourceLabel, stringResource(R.string.lyrics_offset_range))
                .joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
