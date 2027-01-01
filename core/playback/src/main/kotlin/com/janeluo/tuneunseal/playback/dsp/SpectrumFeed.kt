package com.janeluo.tuneunseal.playback.dsp

/**
 * Thread-safe spectrum sampling bridge between the real-time audio thread
 * (which pushes processed frames) and the UI snapshot loop (~30 fps).
 *
 * The audio thread only appends mono samples to a bounded ring buffer under a
 * short lock; the FFT snapshot runs on the caller's thread. When playback is
 * paused or stopped, [snapshot] clears the buffer and returns all zeros.
 */
class SpectrumFeed {
    private val lock = Any()
    private val tap = SpectrumTap()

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

    /** Clear stored history (pause/stop). */
    fun clear() {
        synchronized(lock) { tap.clear() }
    }

    /**
     * 32-band snapshot for the latest samples. When [playing] is false the
     * ring buffer is cleared and every band is `0.0`.
     */
    fun snapshot(playing: Boolean): FloatArray {
        synchronized(lock) {
            if (!playing) {
                tap.clear()
                return FloatArray(SPECTRUM_BANDS)
            }
            return tap.snapshot(sampleRate)
        }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE: Int = 44_100
    }
}
