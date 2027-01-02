package com.janeluo.tuneunseal.online

import android.content.Context
import android.os.Build
import com.janeluo.tuneunseal.R
import com.janeluo.tuneunseal.core.designsystem.R as DsR
import com.janeluo.tuneunseal.feature.online.OnlineBatchUi
import com.janeluo.tuneunseal.feature.online.OnlineDownloadRowUi
import com.janeluo.tuneunseal.feature.online.OnlineDownloadStatus
import com.janeluo.tuneunseal.feature.online.OnlineSourceUi
import com.janeluo.tuneunseal.feature.online.OnlineUiState
import com.janeluo.tuneunseal.feature.online.onlineSourceName
import com.janeluo.tuneunseal.feature.online.pruneSelection
import com.janeluo.tuneunseal.feature.online.toggleSelectAllVisible
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.Settings
import com.janeluo.tuneunseal.model.clampOnlineLimit
import com.janeluo.tuneunseal.online.OnlinePluginAvailability
import com.janeluo.tuneunseal.plugin.host.PluginManager
import com.janeluo.tuneunseal.plugin.PluginHostWiring
import com.janeluo.tuneunseal.playback.PlaybackController
import com.janeluo.tuneunseal.playback.PlaybackControllerHolder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Monotonic search generation: events from an older search are ignored. */
class SearchGenerationTracker {
    private var current: Long = 0L

    @Synchronized
    fun begin(): Long = ++current

    @Synchronized
    fun isCurrent(generation: Long): Boolean = generation == current

    @Synchronized
    fun invalidate() {
        current += 1
    }
}

/** Process-wide online search/download coordinator (one per app process). */
object OnlineHost {
    @Volatile
    private var cached: OnlineCoordinator? = null

    fun get(context: Context): OnlineCoordinator =
        cached ?: synchronized(this) {
            cached ?: create(context.applicationContext).also { cached = it }
        }

    private fun create(app: Context): OnlineCoordinator {
        val pluginBinding = PluginHostWiring.get(app)
        val controller = PlaybackControllerHolder.get(app)
        return OnlineCoordinator(
            appContext = app,
            manager = pluginBinding.manager,
            controller = controller,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }
}

/**
 * App-scoped online coordinator bridging [OnlineService] (search, cache-first
 * playback, downloads), persisted [Settings], the download queue/foreground
 * service and the Compose [OnlineUiState].
 */
class OnlineCoordinator(
    private val appContext: Context,
    private val manager: PluginManager,
    private val controller: PlaybackController,
    private val scope: CoroutineScope,
    private val serviceFactory: (PluginManager) -> OnlineService = { manager ->
        OnlineService(OnlineConfig(), PluginManagerOnlineGateway(manager))
    },
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val filesDirPath: String = appContext.filesDir.path,
    private val cacheDir: File = appContext.cacheDir,
) {
    private val service: OnlineService = serviceFactory(manager)

    val queue: OnlineDownloadQueue = OnlineDownloadQueue(
        engine = OnlineDownloadEngine { track, directory ->
            service.downloadOnlineTrack(track, directory)
        },
        scope = scope,
        concurrency = 3,
        onSingleComplete = ::onSingleDownloadComplete,
        onBatchComplete = ::onBatchDownloadComplete,
    )

    private val generation = SearchGenerationTracker()
    private var searchJob: Job? = null
    private var playJob: Job? = null
    private val playLock = Any()
    private var playGeneration = 0L
    private val sourcesLock = Any()
    private var sourcesGeneration = 0L

    @Volatile
    private var availableSources: List<OnlinePluginSource> = emptyList()

    @Volatile
    private var pluginAvailability: OnlinePluginAvailability = OnlinePluginAvailability.NOT_INSTALLED

    private val _state = MutableStateFlow(
        OnlineUiState(
            downloadDirDisplay = planDownloadDir(
                controller.settings.value.downloadDir,
                sdkInt,
                filesDirPath,
            ).displayPath,
        ),
    )
    val state: StateFlow<OnlineUiState> = _state.asStateFlow()

    init {
        scope.launch {
            controller.settings.collect { settings -> applySettings(settings) }
        }
        scope.launch {
            queue.state.collect { queueState -> applyQueueState(queueState) }
        }
        refreshSources()
    }

    // ------------------------------------------------------------------ sources / settings

    fun refreshSources() {
        // Only the most recent refresh may publish its snapshot; overlapping
        // refreshes (init / resume / plugin changes) cannot regress sources.
        val gen = synchronized(sourcesLock) {
            sourcesGeneration += 1
            sourcesGeneration
        }
        scope.launch {
            val sources = withContext(Dispatchers.IO) {
                runCatching { discoverOnlineSources(manager) }.getOrDefault(emptyList())
            }
            val availability = withContext(Dispatchers.IO) {
                runCatching { classifyOnlineAvailability(manager) }.getOrElse {
                    if (sources.isEmpty()) {
                        OnlinePluginAvailability.NOT_INSTALLED
                    } else {
                        OnlinePluginAvailability.READY
                    }
                }
            }
            synchronized(sourcesLock) {
                if (sourcesGeneration != gen) return@launch
                availableSources = sources
                pluginAvailability = availability
            }
            applySettings(controller.settings.value)
        }
    }

    private fun applySettings(settings: Settings) {
        val plan = planDownloadDir(settings.downloadDir, sdkInt, filesDirPath)
        val availableIds = availableSources.map { it.id }
        val effective = settings.onlineSelectedSourcesFor(availableIds).toSet()
        val sourcesUi = availableSources.map { source ->
            OnlineSourceUi(id = source.id, name = source.name, selected = source.id in effective)
        }
        _state.update { current ->
            current.copy(
                sources = sourcesUi,
                availability = pluginAvailability,
                limit = settings.onlineLimit,
                downloadDirDisplay = plan.displayPath,
                downloadDirIsCustom = plan.mode == DownloadDirMode.SAF_TREE,
            )
        }
    }

    private fun updateSettingsFresh(transform: (Settings) -> Settings) {
        controller.updateSettingsFresh(transform) { saved -> applySettings(saved) }
    }

    fun toggleSource(sourceId: String, selected: Boolean) {
        if (availableSources.none { it.id == sourceId }) return
        // Optimistic UI update; the persisted result re-applies via settings flow.
        _state.update { current ->
            current.copy(
                sources = current.sources.map { source ->
                    if (source.id == sourceId) source.copy(selected = selected) else source
                },
            )
        }
        val availableIds = availableSources.map { it.id }
        updateSettingsFresh { settings ->
            settings.toggledOnlineSource(sourceId, selected, availableIds)
        }
    }

    fun selectAllSources(select: Boolean) {
        val availableIds = availableSources.map { it.id }
        _state.update { current ->
            current.copy(
                sources = current.sources.map { source -> source.copy(selected = select) },
            )
        }
        updateSettingsFresh { settings ->
            settings.withOnlineSelectedSources(if (select) availableIds else emptyList())
        }
    }

    fun setLimit(limit: Int) {
        val clamped = clampOnlineLimit(limit)
        if (_state.value.limit == clamped) return
        _state.update { it.copy(limit = clamped) }
        updateSettingsFresh { settings -> settings.withOnlineLimit(clamped) }
    }

    /** Persist a custom SAF tree URI (empty restores the platform default). */
    fun setDownloadDir(treeUri: String) {
        val trimmed = treeUri.trim()
        val plan = planDownloadDir(trimmed, sdkInt, filesDirPath)
        _state.update {
            it.copy(
                downloadDirDisplay = plan.displayPath,
                downloadDirIsCustom = plan.mode == DownloadDirMode.SAF_TREE,
            )
        }
        updateSettingsFresh { settings -> settings.withDownloadDir(trimmed) }
    }

    // ------------------------------------------------------------------ search

    fun setQuery(query: String) {
        _state.update { it.copy(query = query, validationMessage = null) }
    }

    fun setFilter(filter: String) {
        _state.update { it.copy(filterText = filter) }
    }

    fun setShowHidden(show: Boolean) {
        _state.update { it.copy(showHidden = show) }
    }

    fun toggleSelect(track: OnlineTrack) {
        if (!track.playable) return
        val key = track.key()
        _state.update { current ->
            val keys = current.selectedKeys
            current.copy(
                selectedKeys = if (key in keys) keys - key else keys + key,
            )
        }
    }

    fun toggleSelectAll(select: Boolean) {
        _state.update { current ->
            current.copy(
                selectedKeys = toggleSelectAllVisible(
                    current.selectedKeys,
                    current.visibleTracks,
                    select,
                ),
            )
        }
    }

    private fun validationMessage(
        query: String,
        availability: OnlinePluginAvailability,
        selectedCount: Int,
    ): String? = when {
        query.trim().isEmpty() -> appContext.getString(DsR.string.online_validation_empty_query)
        availability == OnlinePluginAvailability.NOT_INSTALLED ->
            appContext.getString(DsR.string.online_validation_no_plugins)
        availability == OnlinePluginAvailability.DISABLED_OR_INVALID ->
            appContext.getString(DsR.string.online_validation_disabled_plugins)
        selectedCount <= 0 -> appContext.getString(DsR.string.online_validation_no_sources)
        else -> null
    }

    fun search() {
        val snapshot = _state.value
        if (snapshot.searching) return
        val selected = snapshot.sources.filter { it.selected }.map { it.id }
        val validation = validationMessage(snapshot.query, snapshot.availability, selected.size)
        if (validation != null) {
            _state.update { it.copy(validationMessage = validation, statusMessage = null) }
            return
        }
        val query = snapshot.query
        val limit = snapshot.limit
        val gen = generation.begin()
        searchJob?.cancel()
        // Desktop parity: a new search resets inline download states while
        // already running download tasks keep writing in the background.
        queue.clearFinishedRows()
        synchronized(playLock) {
            if (_state.value.playingKey != null) {
                playGeneration += 1
                playJob?.cancel()
            }
        }
        _state.update {
            it.copy(
                searching = true,
                hasSearched = true,
                probing = false,
                completedSourceIds = emptySet(),
                failedSourceIds = emptySet(),
                tracks = emptyList(),
                sourceErrors = emptyList(),
                selectedKeys = emptySet(),
                playingKey = if (it.playingKey != null) null else it.playingKey,
                playingTitle = if (it.playingTitle != null) null else it.playingTitle,
                validationMessage = null,
                statusMessage = null,
            )
        }
        searchJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    service.search(
                        OnlineSearchOptions(query = query, limit = limit, sources = selected),
                    ) { event ->
                        if (generation.isCurrent(gen)) {
                            onSearchEvent(gen, selected.size, event)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation.isCurrent(gen)) {
                    _state.update {
                        it.copy(
                            searching = false,
                            probing = false,
                            statusMessage = e.message ?: e.javaClass.simpleName,
                        )
                    }
                }
            } finally {
                if (generation.isCurrent(gen)) {
                    _state.update { it.copy(searching = false, probing = false) }
                }
            }
        }
    }

    private fun onSearchEvent(gen: Long, selectedCount: Int, event: OnlineSearchEvent) {
        when (event) {
            is OnlineSearchEvent.SourceFinished -> {
                val sourceId = event.sourceId
                val eventError = event.error
                _state.update { current ->
                    val completed = current.completedSourceIds + sourceId
                    val failed = if (eventError != null) {
                        current.failedSourceIds + sourceId
                    } else {
                        current.failedSourceIds - sourceId
                    }
                    val errors = if (eventError != null) {
                        current.sourceErrors.filterNot { it.sourceId == sourceId } +
                            OnlineSourceError(sourceId, eventError)
                    } else {
                        current.sourceErrors.filterNot { it.sourceId == sourceId }
                    }
                    val tracks = if (eventError == null) {
                        current.tracks.filterNot { it.sourceId == sourceId } + event.rows
                    } else {
                        current.tracks
                    }
                    val stageADone = selectedCount > 0 && completed.size >= selectedCount
                    current.copy(
                        completedSourceIds = completed,
                        failedSourceIds = failed,
                        sourceErrors = errors,
                        tracks = tracks,
                        probing = stageADone && current.searching,
                        selectedKeys = pruneSelection(current.selectedKeys, tracks),
                    )
                }
            }
            is OnlineSearchEvent.Done -> {
                val result = event.result
                _state.update { current ->
                    val failed = result.errors.map { it.sourceId }.toSet()
                    current.copy(
                        tracks = result.tracks,
                        sourceErrors = result.errors,
                        failedSourceIds = failed,
                        completedSourceIds = current.completedSourceIds + failed,
                        selectedKeys = pruneSelection(current.selectedKeys, result.tracks),
                        searching = false,
                        probing = false,
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ playback

    fun play(track: OnlineTrack) {
        if (!track.playable) return
        val key = track.key()
        if (_state.value.playingKey == key) return
        val gen = synchronized(playLock) {
            playGeneration += 1
            playGeneration
        }
        playJob?.cancel()
        val loading = appContext.getString(DsR.string.online_status_loading_audio, track.title)
        _state.update { it.copy(playingKey = key, playingTitle = track.title, statusMessage = loading) }
        playJob = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    service.acquireOnlineAudio(track, cacheDir)
                }
                if (!isCurrentPlay(gen)) return@launch
                val sourceName = onlineSourceName(
                    availableSources.map { OnlineSourceUi(it.id, it.name, true) },
                    track.sourceId,
                )
                val item = QueueItem(
                    id = onlineQueueItemId(track),
                    title = track.title.ifBlank { "—" },
                    artist = track.artist,
                    album = track.album,
                    path = file.absolutePath,
                    durationMs = track.durationMs,
                    sourceLabel = sourceName,
                )
                controller.playQueue(listOf(item), 0)
                if (!isCurrentPlay(gen)) return@launch
                _state.update { current ->
                    if (current.playingKey == key) {
                        current.copy(
                            playingKey = null,
                            playingTitle = null,
                            statusMessage = null,
                        )
                    } else {
                        current
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isCurrentPlay(gen)) {
                    _state.update { current ->
                        if (current.playingKey == key) {
                            current.copy(
                                playingKey = null,
                                playingTitle = null,
                                statusMessage = e.message ?: e.javaClass.simpleName,
                            )
                        } else {
                            current
                        }
                    }
                }
            }
        }
    }

    private fun isCurrentPlay(gen: Long): Boolean = synchronized(playLock) { playGeneration == gen }

    // ------------------------------------------------------------------ downloads

    fun downloadSingle(track: OnlineTrack) {
        if (!track.playable) return
        val directory = resolveDownloadDirectory(appContext, controller.settings.value.downloadDir)
        if (!queue.enqueueSingle(track, directory)) {
            setStatus(appContext.getString(DsR.string.online_selected_downloading))
            return
        }
        setStatus(appContext.getString(DsR.string.online_downloading_single, track.title))
        OnlineDownloadService.start(appContext)
    }

    fun downloadBatch(tracks: List<OnlineTrack>) {
        val playable = tracks.filter { it.playable }
        if (playable.isEmpty()) {
            setStatus(appContext.getString(DsR.string.online_no_downloadable_selected))
            return
        }
        val directory = resolveDownloadDirectory(appContext, controller.settings.value.downloadDir)
        when (val outcome = queue.enqueueBatch(playable, directory)) {
            BatchEnqueueOutcome.Empty ->
                setStatus(appContext.getString(DsR.string.online_no_downloadable_selected))
            BatchEnqueueOutcome.AllInFlight ->
                setStatus(appContext.getString(DsR.string.online_selected_downloading))
            is BatchEnqueueOutcome.Accepted -> {
                setStatus(appContext.getString(DsR.string.online_batch_started, outcome.accepted))
                OnlineDownloadService.start(appContext)
            }
        }
    }

    private fun onSingleDownloadComplete(result: SingleDownloadResult) {
        val outcome = result.outcome
        val message = if (outcome != null) {
            if (outcome.coverWarning != null) {
                appContext.getString(DsR.string.online_downloaded, outcome.fileName) + "\n" +
                    appContext.getString(DsR.string.online_cover_warning_message, outcome.coverWarning)
            } else {
                appContext.getString(DsR.string.online_downloaded, outcome.fileName)
            }
        } else {
            result.error ?: appContext.getString(DsR.string.online_status_failed)
        }
        setStatus(message)
    }

    private fun batchSummaryText(summary: BatchDownloadSummary): String {
        val base = if (summary.coverWarnings > 0) {
            appContext.getString(
                DsR.string.online_batch_done_cover,
                summary.success,
                summary.failure,
                summary.coverWarnings,
            )
        } else {
            appContext.getString(DsR.string.online_batch_done, summary.success, summary.failure)
        }
        val parts = mutableListOf(base)
        summary.firstCoverWarning?.let {
            parts.add(appContext.getString(DsR.string.online_batch_first_cover_warning, it))
        }
        summary.firstError?.let {
            parts.add(appContext.getString(DsR.string.online_batch_first_error, it))
        }
        return parts.joinToString("\n")
    }

    private fun onBatchDownloadComplete(summary: BatchDownloadSummary) {
        setStatus(batchSummaryText(summary))
    }

    private fun applyQueueState(queueState: OnlineDownloadQueueState) {
        val rows = queueState.rows.mapValues { (_, row) ->
            OnlineDownloadRowUi(
                status = when (row.status) {
                    DownloadTaskStatus.QUEUED -> OnlineDownloadStatus.QUEUED
                    DownloadTaskStatus.RUNNING -> OnlineDownloadStatus.RUNNING
                    DownloadTaskStatus.SUCCESS -> OnlineDownloadStatus.SUCCESS
                    DownloadTaskStatus.FAILED -> OnlineDownloadStatus.FAILED
                },
                message = row.message,
                fileName = row.fileName,
                coverWarning = row.coverWarning,
            )
        }
        val batch = queueState.batch?.let { progress ->
            val finishedSummary = if (!progress.active) {
                (queueState.lastCompletion as? DownloadCompletion.Batch)?.summary
            } else {
                null
            }
            OnlineBatchUi(
                total = progress.total,
                done = progress.done,
                success = progress.success,
                failure = progress.failure,
                coverWarnings = progress.coverWarnings,
                active = progress.active,
                summaryMessage = finishedSummary?.let { batchSummaryText(it) },
                firstError = progress.firstError,
            )
        }
        _state.update { it.copy(downloadRows = rows, batch = batch) }
    }

    private fun setStatus(message: String?) {
        _state.update { it.copy(statusMessage = message) }
    }
}

/** Queue id for an online track (`online:{source_id}:{track.id}`). */
fun onlineQueueItemId(track: OnlineTrack): String = "online:${track.sourceId}:${track.id}"
