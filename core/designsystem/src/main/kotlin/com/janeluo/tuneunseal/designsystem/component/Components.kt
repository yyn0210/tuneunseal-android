package com.janeluo.tuneunseal.designsystem.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.format.Formatters
import com.janeluo.tuneunseal.designsystem.model.AlbumUiModel
import com.janeluo.tuneunseal.designsystem.model.ArtistUiModel
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.model.formatTrackSubtitle
import com.janeluo.tuneunseal.model.PlaylistLogic
import com.janeluo.tuneunseal.model.PlaylistNameError
import com.janeluo.tuneunseal.designsystem.theme.TabularNumberStyle
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealDimens
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealThemeExt
import androidx.compose.ui.res.stringResource

/** Placeholder cover: colored tile with a category icon (no image library in M1). */
@Composable
fun CoverArt(
    seed: String,
    size: Dp,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(8.dp),
    icon: ImageVector = Icons.Rounded.MusicNote,
    circular: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val palette = remember {
        listOf(
            colors.secondaryContainer to colors.onSecondaryContainer,
            colors.tertiaryContainer to colors.onTertiaryContainer,
            colors.primaryContainer to colors.onPrimaryContainer,
            colors.surfaceContainerHighest to colors.onSurfaceVariant,
        )
    }
    val pair = remember(seed, colors) { palette[Math.floorMod(seed.hashCode(), palette.size)] }
    Box(
        modifier = modifier
            .size(size)
            .clip(if (circular) CircleShape else shape)
            .background(pair.first),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = pair.second,
            modifier = Modifier.size(size * 0.42f),
        )
    }
}

/** Section title with an optional trailing text action. */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(actionLabel)
            }
        }
    }
}

/**
 * Local track list row (72dp minimum height). [selected] non-null shows a
 * checkbox (used by multi-select and "add tracks"); [trailingLabel] replaces
 * the trailing area with a short state label ("Added").
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    track: TrackUiModel,
    modifier: Modifier = Modifier,
    index: Int? = null,
    selected: Boolean? = null,
    enabled: Boolean = true,
    showDuration: Boolean = true,
    trailingLabel: String? = null,
    highlight: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
) {
    val alpha = if (enabled) 1f else 0.5f
    val interactionModifier = if (selected != null) {
        Modifier
            .toggleable(
                value = selected,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onClick() },
            )
            .selectionState(selected)
    } else {
        Modifier.combinedClickable(
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = TuneUnsealDimens.trackRowMinHeight)
            .background(
                if (selected == true) {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                } else {
                    Color.Transparent
                },
            )
            .then(interactionModifier)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) {
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                enabled = enabled,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.width(4.dp))
        }
        if (index != null) {
            Text(
                text = index.toString(),
                style = TabularNumberStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .width(24.dp)
                    .padding(end = 4.dp),
            )
            Spacer(Modifier.width(4.dp))
        }
        CoverArt(seed = track.id, size = TuneUnsealDimens.coverList, modifier = Modifier.alpha(alpha))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            HighlightedText(
                text = track.title,
                highlight = highlight,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
                maxLines = 1,
            )
            Text(
                text = track.localizedSubtitle(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailingLabel != null) {
            Text(
                text = trailingLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        } else if (showDuration) {
            Text(
                text = Formatters.formatDuration(track.durationMs),
                style = TabularNumberStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        if (onMore != null) {
            IconButton(onClick = onMore, modifier = Modifier.size(48.dp), enabled = enabled) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.more_for_track, track.title),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Text that highlights the first case-insensitive occurrence of [highlight]. */
@Composable
fun HighlightedText(
    text: String,
    highlight: String?,
    style: androidx.compose.ui.text.TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    val query = highlight?.trim().orEmpty()
    val index = if (query.isEmpty()) -1 else text.indexOf(query, ignoreCase = true)
    if (index < 0) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier,
        )
        return
    }
    val highlighted = androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        addStyle(
            style = androidx.compose.ui.text.SpanStyle(
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            ),
            start = index,
            end = index + query.length,
        )
    }
    Text(
        text = highlighted,
        style = style,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun PlaylistRow(
    name: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onMore: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .combinedClickableCompat(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(TuneUnsealDimens.coverList)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onMore != null) {
            IconButton(onClick = onMore, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.more_for_playlist, name),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier =
    this.then(
        Modifier.combinedClickable(
            role = Role.Button,
            onClick = onClick,
        ),
    )

/** Album card (default 140dp wide in rows, fillMaxWidth in grids). */
@Composable
fun AlbumCard(
    album: AlbumUiModel,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .combinedClickableCompat(onClick = onClick)
            .padding(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            CoverArt(
                seed = album.name,
                size = 140.dp,
                icon = Icons.Rounded.Album,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = album.name,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(
                R.string.album_card_meta,
                album.artist.ifBlank { stringResource(R.string.unknown_artist) },
                album.trackCount,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}


@Composable
fun ArtistRow(
    artist: ArtistUiModel,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .combinedClickableCompat(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(
            seed = artist.name,
            size = 48.dp,
            icon = Icons.Rounded.Person,
            circular = true,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.artist_row_meta, artist.albumCount, artist.trackCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Centered empty/blocked state. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String? = null,
    modifier: Modifier = Modifier,
    primaryLabel: String? = null,
    onPrimary: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    primaryEnabled: Boolean = true,
    secondaryEnabled: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (description != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (primaryLabel != null && onPrimary != null) {
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onPrimary,
                enabled = primaryEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(primaryLabel)
            }
        }
        if (secondaryLabel != null && onSecondary != null) {
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = onSecondary,
                enabled = secondaryEnabled,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(secondaryLabel)
            }
        }
    }
}

@Composable
fun ErrorState(
    title: String,
    description: String,
    retryLabel: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    EmptyState(
        icon = Icons.Rounded.ErrorOutline,
        title = title,
        description = description,
        modifier = modifier,
        primaryLabel = if (onRetry != null) retryLabel else null,
        onPrimary = onRetry,
        secondaryLabel = secondaryLabel,
        onSecondary = onSecondary,
    )
}

@Composable
fun LoadingState(message: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Inline error/warning banner used by the tag editor and forms. */
@Composable
fun ErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
    title: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val extended = TuneUnsealThemeExt.colors
    val container = if (warning) extended.warningContainer else MaterialTheme.colorScheme.errorContainer
    val content = if (warning) extended.onWarningContainer else MaterialTheme.colorScheme.onErrorContainer
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (warning) Icons.Rounded.Warning else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                if (title != null) {
                    Text(text = title, style = MaterialTheme.typography.titleSmall)
                }
                Text(text = message, style = MaterialTheme.typography.bodySmall)
            }
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    colors = ButtonDefaults.textButtonColors(contentColor = content),
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

@Composable
fun InfoBanner(
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.Info,
) {
    val extended = TuneUnsealThemeExt.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = extended.warningContainer,
        contentColor = extended.onWarningContainer,
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}

/**
 * Create/rename playlist dialog. Local validation mirrors
 * `PlaylistLogic.validatePlaylistName`; [externalError] shows async failures
 * and [isSaving] disables actions while a save is in flight.
 */
@Composable
fun PlaylistNameDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    existingNames: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    excludeName: String? = null,
    isSaving: Boolean = false,
    externalError: String? = null,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var touched by remember(initialName) { mutableStateOf(false) }
    var confirmAttempted by remember(initialName) { mutableStateOf(false) }
    // A new async error re-arms the message; editing the field clears it.
    var externalVisible by remember(externalError) { mutableStateOf(externalError != null) }
    val focusRequester = remember { FocusRequester() }
    val trimmed = name.trim()
    // Single source of truth: data-layer rule + structured error code.
    val localCode: PlaylistNameError? = remember(trimmed, existingNames, excludeName) {
        PlaylistLogic.validatePlaylistNameAgainstNames(
            existingNames = if (excludeName == null) {
                existingNames
            } else {
                existingNames.toMutableList().also { it.remove(excludeName) }
            },
            name = trimmed,
        )
    }
    val localError: String? = localCode?.let { code ->
        when (code) {
            PlaylistNameError.EMPTY -> stringResource(R.string.playlist_name_empty)
            PlaylistNameError.TOO_LONG -> stringResource(
                R.string.playlist_name_too_long,
                com.janeluo.tuneunseal.model.MAX_PLAYLIST_NAME_CHARS,
            )
            PlaylistNameError.DUPLICATE -> stringResource(R.string.playlist_name_duplicate)
        }
    }
    val showLocal = localError != null && (touched || confirmAttempted)
    val asyncError = externalError?.takeIf { externalVisible }
    val visibleError: String? = if (showLocal) localError else asyncError
    val counter = remember(trimmed) { PlaylistLogic.playlistNameLength(trimmed) }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        touched = true
                        externalVisible = false
                    },
                    label = { Text(stringResource(R.string.playlist_name_label)) },
                    singleLine = true,
                    enabled = !isSaving,
                    isError = visibleError != null,
                    supportingText = {
                        Row(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = visibleError.orEmpty(),
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics {
                                        if (visibleError != null) {
                                            error(visibleError)
                                            liveRegion = LiveRegionMode.Polite
                                        }
                                    },
                            )
                            Text(
                                text = stringResource(
                                    R.string.playlist_name_counter,
                                    counter,
                                    com.janeluo.tuneunseal.model.MAX_PLAYLIST_NAME_CHARS,
                                ),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (!isSaving && localCode == null) onConfirm(trimmed) else confirmAttempted = true
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (localCode != null) confirmAttempted = true else onConfirm(trimmed)
                },
                enabled = !isSaving,
            ) {
                if (isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
fun SkeletonRow(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SkeletonBox(Modifier.size(48.dp), RoundedCornerShape(8.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            SkeletonBox(Modifier.fillMaxWidth(0.6f).height(14.dp), RoundedCornerShape(4.dp))
            Spacer(Modifier.height(8.dp))
            SkeletonBox(Modifier.fillMaxWidth(0.4f).height(10.dp), RoundedCornerShape(4.dp))
        }
    }
}

@Composable
fun SkeletonBox(modifier: Modifier = Modifier, shape: RoundedCornerShape = RoundedCornerShape(8.dp)) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    )
}

/** Clickable 56dp search entry bar used on Home. */
@Composable
fun SearchEntryBar(
    placeholder: String,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .semantics { this.contentDescription = contentDescription },
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Rounded.ArrowForward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Stat tile (number + label) on Home. */
@Composable
fun StatTile(count: Int, label: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A11y state description helper for selection rows. */
@Composable
fun Modifier.selectionState(selected: Boolean): Modifier {
    val selectedLabel = stringResource(if (selected) R.string.selected_state else R.string.not_selected_state)
    return this.semantics { stateDescription = selectedLabel }
}

@Composable
fun CountBadge(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** Localized "artist · album" subtitle; blank fields resolve to string resources. */
@Composable
fun TrackUiModel.localizedSubtitle(): String = formatTrackSubtitle(
    artist = artist,
    album = album,
    unknownArtist = stringResource(R.string.unknown_artist),
    unknownAlbum = stringResource(R.string.unknown_album),
)
