package com.janeluo.tuneunseal.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.ConfirmDialog
import com.janeluo.tuneunseal.designsystem.component.CoverArt
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.QueueRow
import com.janeluo.tuneunseal.designsystem.component.localizedSubtitle
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.format.Formatters
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.playback.PlaybackSnapshot

/** Queue page: current queue list with jump, play-next, remove and clear. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    snapshot: PlaybackSnapshot,
    canAddTracks: Boolean,
    onBack: () -> Unit,
    onJump: (Int) -> Unit,
    onPlayNext: (QueueItem) -> Unit,
    onRemove: (Int) -> Unit,
    onClear: () -> Unit,
    onAddTracks: () -> Unit,
    onGoLibrary: () -> Unit,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmClear by remember { mutableStateOf(false) }
    val pagePadding = pageHorizontalPadding()
    val current = snapshot.current
    if (confirmClear) {
        ConfirmDialog(
            title = stringResource(R.string.queue_clear_confirm_title),
            message = stringResource(R.string.queue_clear_confirm_desc),
            confirmLabel = stringResource(R.string.action_clear_queue),
            dismissLabel = stringResource(R.string.action_cancel),
            onConfirm = {
                confirmClear = false
                onClear()
            },
            onDismiss = { confirmClear = false },
        )
    }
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
                title = {
                    Text(
                        text = stringResource(R.string.queue_title, snapshot.queueLen),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (snapshot.queue.isNotEmpty()) {
                        TextButton(
                            onClick = { confirmClear = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.action_clear_queue))
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (snapshot.queue.isEmpty()) {
            EmptyState(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                title = stringResource(R.string.queue_empty_title),
                description = stringResource(R.string.queue_empty_desc),
                primaryLabel = stringResource(R.string.action_go_library),
                onPrimary = onGoLibrary,
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        CenteredContent(modifier = Modifier.padding(padding)) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = pagePadding, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.queue_title, snapshot.queueLen),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (canAddTracks) {
                        OutlinedButton(
                            onClick = onAddTracks,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.action_add_to_queue))
                        }
                    }
                }
                if (current != null) {
                    CurrentQueueSummaryCard(
                        item = current,
                        onClick = onOpenPlayer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = pagePadding, vertical = 4.dp),
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    itemsIndexed(snapshot.queue, key = { index, item -> "$index-${item.id}" }) { index, item ->
                        QueueRow(
                            coverSeed = item.id,
                            title = item.title.ifBlank { stringResource(R.string.unknown_title) },
                            subtitle = queueSubtitle(item),
                            durationLabel = Formatters.formatDuration(item.durationMs),
                            isCurrent = index == snapshot.queueIndex,
                            onClick = { onJump(index) },
                            onPlayNext = { onPlayNext(item) },
                            onRemove = { onRemove(index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun queueSubtitle(item: QueueItem): String {
    val artist = item.artist.ifBlank { stringResource(R.string.unknown_artist) }
    val album = item.album.ifBlank { stringResource(R.string.unknown_album) }
    return stringResource(R.string.player_artist_album, artist, album)
}

@Composable
private fun CurrentQueueSummaryCard(
    item: QueueItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverArt(seed = item.id, size = 48.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.title.ifBlank { stringResource(R.string.unknown_title) },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = queueSubtitle(item),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val selectedSaver = listSaver<List<String>, String>(
    save = { it },
    restore = { it },
)

/** Multi-select library picker that appends selected tracks to the queue. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueAddTracksScreen(
    allTracks: List<TrackUiModel>,
    onBack: () -> Unit,
    onImportMusic: () -> Unit,
    onAdd: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(stateSaver = selectedSaver) {
        mutableStateOf(emptyList<String>())
    }
    val pagePadding = pageHorizontalPadding()
    val q = query.trim()
    val filtered = if (q.isEmpty()) {
        allTracks
    } else {
        allTracks.filter {
            it.title.contains(q, ignoreCase = true) ||
                it.artist.contains(q, ignoreCase = true) ||
                it.album.contains(q, ignoreCase = true)
        }
    }
    BackHandler {
        when {
            selected.isNotEmpty() -> selected = emptyList()
            query.isNotEmpty() -> query = ""
            else -> onBack()
        }
    }
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                title = { Text(stringResource(R.string.queue_add_tracks_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = { onAdd(selected) },
                        enabled = selected.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.add_tracks_action, selected.size))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.add_tracks_search_placeholder)) },
                leadingIcon = {
                    Icon(imageVector = Icons.Rounded.Search, contentDescription = null)
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = pagePadding, vertical = 8.dp),
            )
            when {
                allTracks.isEmpty() -> CenteredContent {
                    EmptyState(
                        icon = Icons.Rounded.MusicNote,
                        title = stringResource(R.string.add_tracks_empty_library),
                        description = stringResource(R.string.add_tracks_empty_library_desc),
                        primaryLabel = stringResource(R.string.action_import_music),
                        onPrimary = onImportMusic,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                filtered.isEmpty() -> CenteredContent {
                    EmptyState(
                        icon = Icons.Rounded.Search,
                        title = stringResource(R.string.add_tracks_no_match),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                else -> CenteredContent {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = pagePadding,
                            end = pagePadding,
                            bottom = 16.dp,
                        ),
                    ) {
                        items(filtered, key = { it.id }) { track ->
                            val checked = track.id in selected
                            QueueAddTrackRow(
                                track = track,
                                checked = checked,
                                onToggle = {
                                    selected = if (checked) {
                                        selected - track.id
                                    } else {
                                        selected + track.id
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueAddTrackRow(
    track: TrackUiModel,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(
                value = checked,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Checkbox(checked = checked, onCheckedChange = null)
        }
        CoverArt(seed = track.id, size = 44.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.localizedSubtitle(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = Formatters.formatDuration(track.durationMs),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 8.dp),
        )
    }
}
