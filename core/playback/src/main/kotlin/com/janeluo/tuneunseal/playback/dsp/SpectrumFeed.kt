package com.janeluo.tuneunseal.playback.dsp

/**
 * Thread-safe spectrum sampling bridge between the real-time audio thread
 * (which pushes processed samples) and the snapshot consumer (~30 fps while
 * the player page is visible).
 *
 * - The audio thread pushes one already-mono-mixed batch per PCM buffer (or
 *   chunk) under a very short lock; it never runs the FFT and never blocks on
 *   it.
 * - [snapshot] holds the ring-buffer lock only long enough to copy the latest
 *   2048 samples into a reusable scratch array, then runs the FFT outside that
 *   lock with a reusable [SpectrumAnalyzer] (own compute lock only).
 * - When playback is paused or stopped, [snapshot] clears the buffer and
 *   returns all zeros.
 */
class SpectrumFeed {
    private val lock = Any()
    private val computeLock = Any()
    private val tap = SpectrumTap()
    private val analyzer = SpectrumAnalyzer()
    private val snapshotScratch = FloatArray(FFT_SIZE)

    @Volatile
    var sampleRate: Int = DEFAULT_SAMPLE_RATE
        private set

    /** Called when the audio pipeline (re)configures its PCM format. */
    fun configure(sampleRate: Int, channelCount: Int) {
        synchronized(lock) {
            this.sampleRate = if (sampleRate > 0) sampleRate else DEFAULT_SAMPLE_RATE
            tap.clear()
        }
    }

    /** Push one interleaved float frame taken after DSP (audio thread). */
    fun pushFrame(frame: FloatArray, channels: Int) {
        if (channels <= 0 || frame.isEmpty()) return
        synchronized(lock) {
            tap.pushFrame(frame, 0, minOf(channels, frame.size))
        }
    }

    /**
     * Push a batch of mono-mixed samples taken after DSP (audio thread).
     * Called once per PCM buffer/chunk instead of once per frame.
     */
    fun pushMonoBatch(samples: FloatArray, count: Int) {
        if (count <= 0 || samples.isEmpty()) return
        synchronized(lock) {
            tap.pushBatch(samples, count)
        }
    }

    /** Clear stored history (pause/stop). */
    fun clear() {
        synchronized(lock) { tap.clear() }
    }

    /**
     * 32-band snapshot for the latest samples. When [playing] is false the
     * ring buffer is cleared and every band is `0.0`.
     */
    fun snapshot(playing: Boolean): FloatArray {
        if (!playing) {
            synchronized(lock) { tap.clear() }
            return FloatArray(SPECTRUM_BANDS)
        }
        synchronized(computeLock) {
            val rate: Int
            val count: Int
            synchronized(lock) {
                rate = sampleRate
                count = tap.copyRecent(FFT_SIZE, snapshotScratch)
            }
            return analyzer.compute(snapshotScratch, count, rate)
        }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE: Int = 44_100
    }
}
