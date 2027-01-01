package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.Settings
import kotlin.random.Random

/**
 * Generates a fresh non-zero shuffle seed per engine creation, matching
 * desktop `fresh_seed()` entropy semantics. Tests can pass an explicit
 * [Random] for deterministic seeds.
 */
internal object ShuffleSeed {
    fun next(random: Random = Random.Default): Long {
        var seed = random.nextLong()
        while (seed == 0L) {
            seed = random.nextLong()
        }
        return seed
    }
}

/**
 * App-layer engine construction. Binds persisted settings, the per-engine
 * random shuffle seed, monotonic/wall clocks and asynchronous persistence
 * hooks into [PlaybackEngine]. Kept as a pure JVM helper so the app layer can
 * assert that the seed reaches the engine's shuffle queue and that metadata
 * updates mark the persisted session dirty.
 */
internal object PlaybackEngineBootstrap {
    fun build(
        backend: PlaybackBackend,
        settings: Settings,
        seed: Long,
        clockMs: () -> Long,
        wallClockMs: () -> Long,
        sessionWriter: SessionWriter,
        recordHistory: HistoryRecorder,
        initialHistoryTop: String?,
        onEvent: (PlaybackEvent) -> Unit,
    ): PlaybackEngine = PlaybackEngine(
        backend = backend,
        mode = settings.playMode,
        seed = seed,
        clockMs = clockMs,
        wallClockMs = wallClockMs,
        sessionWriter = sessionWriter,
        recordHistory = recordHistory,
        initialHistoryTop = initialHistoryTop,
        onEvent = onEvent,
    )
}
