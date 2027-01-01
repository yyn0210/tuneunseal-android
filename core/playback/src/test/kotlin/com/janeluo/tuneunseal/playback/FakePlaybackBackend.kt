package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.QueueItem

/**
 * Deterministic fake audio output mirroring desktop `FakeOutput` in
 * `crates/tuneunseal-player/src/engine.rs` for JVM tests.
 */
class FakePlaybackBackend(
    var fixedDurationMs: Long = 1_000L,
) : PlaybackBackend {
    var loadedItem: QueueItem? = null
        private set
    var playing: Boolean = false
        private set
    var position: Long = 0L
        private set
    var duration: Long = fixedDurationMs
        private set
    var volume: Float = 1f
        private set
    var speed: Double = 1.0
        private set
    var finished: Boolean = false
    var loadCount: Int = 0
        private set
    var playCount: Int = 0
        private set
    var stopCount: Int = 0
        private set

    var failNextLoad: PlaybackError? = null
    var failNextPlay: PlaybackError? = null
    var failNextPause: PlaybackError? = null
    var failNextStop: PlaybackError? = null
    var failNextSeek: PlaybackError? = null
    var asyncError: PlaybackError? = null

    fun advance(deltaMs: Long) {
        if (playing) {
            position = (position + deltaMs).coerceAtMost(duration)
        }
    }

    fun complete() {
        position = duration
        finished = true
    }

    override fun load(item: QueueItem): PlaybackError? {
        failNextLoad?.let { failNextLoad = null; return it }
        loadCount += 1
        loadedItem = item
        position = 0L
        duration = fixedDurationMs
        finished = false
        return null
    }

    override fun play(): PlaybackError? {
        failNextPlay?.let { failNextPlay = null; return it }
        if (loadedItem == null) return PlaybackError.LOAD_FAILED
        playCount += 1
        playing = true
        finished = false
        return null
    }

    override fun pause(): PlaybackError? {
        failNextPause?.let { failNextPause = null; return it }
        playing = false
        return null
    }

    override fun seekTo(positionMs: Long): PlaybackError? {
        failNextSeek?.let { failNextSeek = null; return it }
        position = positionMs.coerceIn(0L, duration)
        finished = false
        return null
    }

    override fun stop(): PlaybackError? {
        failNextStop?.let { failNextStop = null; return it }
        stopCount += 1
        playing = false
        loadedItem = null
        position = 0L
        finished = false
        return null
    }

    override fun setSpeed(speed: Double) {
        this.speed = speed
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
    }

    override fun positionMs(): Long = position

    override fun durationMs(): Long = duration

    override fun isPlaying(): Boolean = playing

    override fun isBuffering(): Boolean = false

    override fun isFinished(): Boolean = finished

    override fun consumeError(): PlaybackError? {
        val err = asyncError
        asyncError = null
        return err
    }
}
