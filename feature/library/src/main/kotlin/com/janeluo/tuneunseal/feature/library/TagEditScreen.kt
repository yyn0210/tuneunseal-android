package com.janeluo.tuneunseal.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.janeluo.tuneunseal.core.designsystem.R
import com.janeluo.tuneunseal.designsystem.component.ConfirmDialog
import com.janeluo.tuneunseal.designsystem.component.CoverArt
import com.janeluo.tuneunseal.designsystem.component.EmptyState
import com.janeluo.tuneunseal.designsystem.component.ErrorBanner
import com.janeluo.tuneunseal.designsystem.component.ErrorState
import com.janeluo.tuneunseal.designsystem.component.InfoBanner
import com.janeluo.tuneunseal.designsystem.component.LoadingState
import com.janeluo.tuneunseal.designsystem.component.pageHorizontalPadding
import com.janeluo.tuneunseal.designsystem.format.Formatters
import com.janeluo.tuneunseal.designsystem.model.TagEditForm
import com.janeluo.tuneunseal.designsystem.model.TrackEditability
import com.janeluo.tuneunseal.designsystem.model.TrackInspectionUi
import com.janeluo.tuneunseal.designsystem.model.TrackUiModel
import com.janeluo.tuneunseal.designsystem.theme.TuneUnsealDimens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagEditScreen(
    track: TrackUiModel?,
    loading: Boolean,
    loadError: Boolean,
    inspection: TrackInspectionUi?,
    saving: Boolean,
    saveError: String?,
    onBack: () -> Unit,
    onRetryInspect: () -> Unit,
    onSaved: () -> Unit,
    onSave: (TagEditForm) -> Unit,
    onClearSaveError: () -> Unit,
) {
    val initial = remember(track?.id) {
        TagEditForm(
            title = track?.title.orEmpty(),
            artist = track?.artist.orEmpty(),
            album = track?.album.orEmpty(),
            lyrics = track?.lyrics.orEmpty(),
        )
    }
    var title by rememberSaveable(track?.id) { mutableStateOf(initial.title) }
    var artist by rememberSaveable(track?.id) { mutableStateOf(initial.artist) }
    var album by rememberSaveable(track?.id) { mutableStateOf(initial.album) }
    var lyrics by rememberSaveable(track?.id) { mutableStateOf(initial.lyrics) }
    var touchedTitle by rememberSaveable(track?.id) { mutableStateOf(false) }
    var attemptedSave by rememberSaveable(track?.id) { mutableStateOf(false) }
    var showDiscard by rememberSaveable { mutableStateOf(false) }
    var wasSaving by rememberSaveable(track?.id) { mutableStateOf(false) }
    var errorClearedFor by rememberSaveable { mutableStateOf<String?>(null) }
    val titleFocus = remember { FocusRequester() }
    val pagePadding = pageHorizontalPadding()

    val form = TagEditForm(title = title, artist = artist, album = album, lyrics = lyrics)
    val dirty = form != initial
    val titleValid = title.trim().isNotEmpty()
    val titleError = (touchedTitle || attemptedSave) && !titleValid
    val editable = inspection?.editability == TrackEditability.EDITABLE
    val readOnly = inspection?.editability == TrackEditability.READ_ONLY_GRANT ||
        inspection?.editability == TrackEditability.NOT_IN_TREE
    val blocked = inspection != null && !editable && !readOnly
    val canSave = editable && dirty && titleValid && !saving

    // Rotation-safe save completion: the ViewModel owns the in-flight state and
    // error, so a rotation mid-save neither re-enables Save nor loses the result.
    LaunchedEffect(saving, saveError) {
        if (wasSaving && !saving && saveError == null) onSaved()
        wasSaving = saving
    }
    // Clear a stale error when entering a different track, but keep the
    // ViewModel-owned save failure visible across rotation/recreation.
    LaunchedEffect(track?.id) {
        val id = track?.id ?: return@LaunchedEffect
        if (errorClearedFor != id) {
            onClearSaveError()
            errorClearedFor = id
        }
    }

    val requestBack: () -> Unit = {
        when {
            saving -> Unit
            dirty -> showDiscard = true
            else -> onBack()
        }
    }

    BackHandler(enabled = (dirty || saving) && !blocked) {
        if (!saving) showDiscard = true
    }

    if (showDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.tag_discard_title),
            message = stringResource(R.string.tag_discard_desc),
            confirmLabel = stringResource(R.string.tag_discard),
            dismissLabel = stringResource(R.string.tag_keep_editing),
            onConfirm = {
                showDiscard = false
                onBack()
            },
            onDismiss = { showDiscard = false },
        )
    }

    val commit: () -> Unit = {
        if (saving) {
            Unit
        } else if (!titleValid) {
            attemptedSave = true
            runCatching { titleFocus.requestFocus() }
        } else if (canSave) {
            attemptedSave = true
            onClearSaveError()
            onSave(form)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                title = { Text(stringResource(R.string.title_edit_tags)) },
                navigationIcon = {
                    IconButton(onClick = requestBack, enabled = !saving) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(horizontal = 16.dp)
                                .size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        TextButton(
                            onClick = commit,
                            enabled = canSave,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.action_save))
                        }
                    }
                },
            )
        },
    ) { padding ->
        when {
            loading || (inspection == null && !loadError && track != null) -> LoadingState(
                message = stringResource(R.string.reading_tags),
                modifier = Modifier.padding(padding),
            )
            track == null || loadError || inspection == null -> ErrorState(
                title = stringResource(R.string.error_read_track),
                description = stringResource(R.string.error_read_library_music_desc),
                retryLabel = stringResource(R.string.action_retry),
                onRetry = onRetryInspect,
                secondaryLabel = stringResource(R.string.action_back),
                onSecondary = onBack,
                modifier = Modifier.padding(padding),
            )
            blocked -> EmptyState(
                icon = Icons.Rounded.Lock,
                title = stringResource(R.string.tag_unsupported_title),
                description = stringResource(R.string.tag_unsupported_desc),
                primaryLabel = stringResource(R.string.action_back),
                onPrimary = onBack,
                modifier = Modifier.padding(padding),
            )
            else -> {
                val durationText = Formatters.formatDuration(inspection.durationMs)
                val sizeText = Formatters.formatBytes(inspection.sizeBytes)
                    ?: stringResource(R.string.track_details_unknown)
                val sourceLabel = inspection.localSourceLabel?.let { label ->
                    stringResource(
                        if (editable) R.string.tag_source_folder_editable else R.string.tag_source_folder_readonly,
                        label,
                    )
                } ?: stringResource(
                    if (editable) R.string.tag_source_single_editable else R.string.tag_source_single_readonly,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = TuneUnsealDimens.formMaxWidth)
                            .fillMaxWidth()
                            .imePadding()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = pagePadding),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CoverArt(seed = track.id, size = 64.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = inspection.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(
                                        R.string.tag_meta_with_size,
                                        inspection.format.uppercase(),
                                        sizeText,
                                        durationText,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = sourceLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (readOnly) {
                            InfoBanner(message = stringResource(R.string.tag_readonly_banner))
                        }
                        if (saveError != null) {
                            ErrorBanner(
                                message = stringResource(R.string.error_save_tags, saveError),
                                actionLabel = stringResource(R.string.action_retry),
                                onAction = { if (canSave) commit() },
                            )
                        }
                        val titleErrorText = stringResource(R.string.tag_title_empty)
                        OutlinedTextField(
                            value = title,
                            onValueChange = {
                                title = it
                                touchedTitle = true
                                onClearSaveError()
                            },
                            label = { Text(stringResource(R.string.tag_field_title)) },
                            singleLine = true,
                            enabled = editable && !saving,
                            isError = titleError,
                            supportingText = if (titleError) {
                                {
                                    Text(
                                        text = titleErrorText,
                                        modifier = Modifier.semantics {
                                            error(titleErrorText)
                                            liveRegion = LiveRegionMode.Polite
                                        },
                                    )
                                }
                            } else {
                                null
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(titleFocus),
                        )
                        OutlinedTextField(
                            value = artist,
                            onValueChange = {
                                artist = it
                                onClearSaveError()
                            },
                            label = { Text(stringResource(R.string.tag_field_artist)) },
                            singleLine = true,
                            enabled = editable && !saving,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = album,
                            onValueChange = {
                                album = it
                                onClearSaveError()
                            },
                            label = { Text(stringResource(R.string.tag_field_album)) },
                            singleLine = true,
                            enabled = editable && !saving,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = lyrics,
                            onValueChange = {
                                lyrics = it
                                onClearSaveError()
                            },
                            label = { Text(stringResource(R.string.tag_field_lyrics)) },
                            enabled = editable && !saving,
                            minLines = 6,
                            maxLines = 12,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (inspection.hasSidecarLrc) {
                            Text(
                                text = stringResource(R.string.tag_lrc_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = stringResource(R.string.tag_write_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}
