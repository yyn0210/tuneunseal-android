package com.janeluo.tuneunseal.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.CenteredContent
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorState
import com.janeluo.tuneunseal.designsystem.component.SearchEntryBar
import com.janeluo.tuneunseal.designsystem.component.SectionHeader
import com.janeluo.tuneunseal.designsystem.component.SkeletonBox
import com.janeluo.tuneunseal.designsystem.component.StatTile
import com.janeluo.tuneunseal.designsystem.component.TrackRow
import com.janeluo.tuneunseal.designsystem.component.WidthClass
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.component.widthClass
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    loading: Boolean,
    loadError: Boolean,
    scanning: Boolean,
    trackCount: Int,
    albumCount: Int,
    artistCount: Int,
    playlistCount: Int,
    favoriteCount: Int,
    historyCount: Int,
    recentTracks: List<TrackUiModel>,
    onRetry: () -> Unit,
    onSearch: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenPlaylists: () -> Unit,
    onOpenRecent: () -> Unit,
    onOpenFavorites: () -> Unit,
    onRequestImport: () -> Unit,
    onImportM3u: () -> Unit,
    onOpenTrack: (TrackUiModel) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                title = { Text(stringResource(R.string.title_home)) },
                actions = {
                    IconButton(onClick = onSearch) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = stringResource(R.string.action_search),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        val pagePadding = pageHorizontalPadding()
        CenteredContent(modifier = Modifier.padding(innerPadding)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = pagePadding),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.height(4.dp))
                SearchEntryBar(
                    placeholder = stringResource(R.string.home_search_placeholder),
                    contentDescription = stringResource(R.string.home_search_cd),
                    onClick = onSearch,
                )
                if (scanning) {
                    ScanningBanner()
                }
                when {
                    loading -> HomeSkeleton()
                    loadError -> ErrorState(
                        title = stringResource(R.string.error_read_library),
                        description = stringResource(R.string.error_read_library_desc),
                        retryLabel = stringResource(R.string.action_retry),
                        onRetry = onRetry,
                    )
                    else -> {
                        if (trackCount > 0) {
                            Text(
                                text = stringResource(R.string.home_eyebrow),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            StatsCard(trackCount, albumCount, artistCount)
                        } else {
                            WelcomeCard(
                                scanning = scanning,
                                onRequestImport = onRequestImport,
                                onImportM3u = onImportM3u,
                            )
                        }
                        SectionHeader(title = stringResource(R.string.home_shortcut_local))
                        ShortcutsGrid(
                            trackCount = trackCount,
                            playlistCount = playlistCount,
                            historyCount = historyCount,
                            favoriteCount = favoriteCount,
                            onOpenLibrary = onOpenLibrary,
                            onOpenPlaylists = onOpenPlaylists,
                            onOpenRecent = onOpenRecent,
                            onOpenFavorites = onOpenFavorites,
                        )
                        if (trackCount > 0) {
                            ImportCard(
                                scanning = scanning,
                                onRequestImport = onRequestImport,
                                onImportM3u = onImportM3u,
                            )
                        }
                        if (recentTracks.isNotEmpty()) {
                            SectionHeader(
                                title = stringResource(R.string.home_recent),
                                actionLabel = stringResource(R.string.action_view_all),
                                onAction = onOpenRecent,
                            )
                            Column {
                                recentTracks.take(3).forEach { track ->
                                    TrackRow(
                                        track = track,
                                        onClick = { onOpenTrack(track) },
                                        onMore = { onOpenTrack(track) },
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun ScanningBanner() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                text = stringResource(R.string.home_scanning),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun StatsCard(trackCount: Int, albumCount: Int, artistCount: Int) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatTile(
                count = trackCount,
                label = stringResource(R.string.home_stat_songs),
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(36.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.outlineVariant,
                ) {}
            }
            StatTile(
                count = albumCount,
                label = stringResource(R.string.home_stat_albums),
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(36.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.outlineVariant,
                ) {}
            }
            StatTile(
                count = artistCount,
                label = stringResource(R.string.home_stat_artists),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ShortcutsGrid(
    trackCount: Int,
    playlistCount: Int,
    historyCount: Int,
    favoriteCount: Int,
    onOpenLibrary: () -> Unit,
    onOpenPlaylists: () -> Unit,
    onOpenRecent: () -> Unit,
    onOpenFavorites: () -> Unit,
) {
    data class Shortcut(
        val icon: ImageVector,
        val title: String,
        val subtitle: String,
        val onClick: () -> Unit,
    )
    val shortcuts = listOf(
        Shortcut(
            icon = Icons.Rounded.LibraryMusic,
            title = stringResource(R.string.home_shortcut_local),
            subtitle = stringResource(R.string.home_shortcut_local_sub, trackCount),
            onClick = onOpenLibrary,
        ),
        Shortcut(
            icon = Icons.AutoMirrored.Rounded.QueueMusic,
            title = stringResource(R.string.home_shortcut_playlists),
            subtitle = stringResource(R.string.home_shortcut_playlists_sub, playlistCount),
            onClick = onOpenPlaylists,
        ),
        Shortcut(
            icon = Icons.Rounded.History,
            title = stringResource(R.string.home_shortcut_recent),
            subtitle = stringResource(R.string.home_shortcut_recent_sub, historyCount),
            onClick = onOpenRecent,
        ),
        Shortcut(
            icon = Icons.Rounded.Favorite,
            title = stringResource(R.string.home_shortcut_favorites),
            subtitle = stringResource(R.string.home_shortcut_favorites_sub, favoriteCount),
            onClick = onOpenFavorites,
        ),
    )
    // Expanded windows fit all four shortcuts in one row; compact stays 2x2.
    if (widthClass() == WidthClass.EXPANDED) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            shortcuts.forEach { shortcut ->
                ShortcutCard(
                    icon = shortcut.icon,
                    title = shortcut.title,
                    subtitle = shortcut.subtitle,
                    onClick = shortcut.onClick,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            shortcuts.chunked(2).forEach { rowShortcuts ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    rowShortcuts.forEach { shortcut ->
                        ShortcutCard(
                            icon = shortcut.icon,
                            title = shortcut.title,
                            subtitle = shortcut.subtitle,
                            onClick = shortcut.onClick,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 96.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WelcomeCard(
    scanning: Boolean,
    onRequestImport: () -> Unit,
    onImportM3u: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            EmptyState(
                icon = Icons.Rounded.LibraryMusic,
                title = stringResource(R.string.home_welcome_title),
                description = stringResource(R.string.home_welcome_desc),
                primaryLabel = stringResource(
                    if (scanning) R.string.action_scanning else R.string.action_import_music,
                ),
                onPrimary = onRequestImport,
                primaryEnabled = !scanning,
                secondaryLabel = stringResource(R.string.action_import_m3u),
                onSecondary = onImportM3u,
                secondaryEnabled = !scanning,
            )
        }
    }
}

@Composable
private fun ImportCard(
    scanning: Boolean,
    onRequestImport: () -> Unit,
    onImportM3u: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.home_import_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(
                    if (scanning) R.string.home_scanning else R.string.home_import_desc,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onRequestImport,
                    enabled = !scanning,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(
                            if (scanning) R.string.action_scanning else R.string.action_import_music,
                        ),
                    )
                }
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = onImportM3u,
                    enabled = !scanning,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_import_m3u))
                }
            }
        }
    }
}

@Composable
private fun HomeSkeleton() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SkeletonBox(Modifier.weight(1f).height(80.dp), RoundedCornerShape(16.dp))
            SkeletonBox(Modifier.weight(1f).height(80.dp), RoundedCornerShape(16.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SkeletonBox(Modifier.weight(1f).height(96.dp), RoundedCornerShape(16.dp))
            SkeletonBox(Modifier.weight(1f).height(96.dp), RoundedCornerShape(16.dp))
        }
    }
}
