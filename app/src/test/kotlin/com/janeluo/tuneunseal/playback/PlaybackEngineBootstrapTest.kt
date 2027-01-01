package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem
import com.janeluo.tuneunseal.model.SessionState
import com.janeluo.tuneunseal.model.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaybackEngineBootstrapTest {

    private var now = 1_000_000L

    private class StubBackend : PlaybackBackend {
        private var playing = false
        private var loaded = false
        private var position = 0L
        private val durationMs = 10_000L

        override fun load(item: QueueItem): PlaybackError? {
            loaded = true
            position = 0L
            return null
        }

        override fun play(): PlaybackError? {
            if (!loaded) return PlaybackError.LOAD_FAILED
            playing = true
            return null
        }

        override fun pause(): PlaybackError? {
            playing = false
            return null
        }

        override fun seekTo(positionMs: Long): PlaybackError? {
            position = positionMs.coerceAtLeast(0L)
            return null
        }

        override fun stop(): PlaybackError? {
            playing = false
            loaded = false
            position = 0L
            return null
        }

        override fun setSpeed(speed: Double) = Unit

        override fun setVolume(volume: Float) = Unit

        override fun positionMs(): Long = position

        override fun durationMs(): Long = if (loaded) durationMs else 0L

        override fun isPlaying(): Boolean = playing
    }

    private fun item(index: Int) = QueueItem(
        id = "track-$index",
        title = "Track $index",
        artist = "Artist",
        album = "Album",
        path = "content://music/$index",
        durationMs = 10_000L,
    )

    private fun buildEngine(
        seed: Long,
        settings: Settings = Settings(playMode = PlayMode.SHUFFLE),
        sessions: MutableList<SessionState> = ArrayList(),
    ): PlaybackEngine = PlaybackEngineBootstrap.build(
        backend = StubBackend(),
        settings = settings,
        seed = seed,
        clockMs = { now },
        wallClockMs = { now },
        sessionWriter = SessionWriter { session, onResult ->
            sessions.add(session)
            onResult(true)
        },
        recordHistory = HistoryRecorder { _, _, onResult -> onResult(true) },
        initialHistoryTop = null,
        onEvent = {},
    )

    @Test
    fun shuffle_seed_is_non_zero_and_not_constant() {
        val seeds = (0 until 200).map { ShuffleSeed.next(Random(it)) }
        assertTrue(seeds.all { it != 0L })
        assertTrue(seeds.toSet().size > 1)

        val zeroFirst = object : Random() {
            private var first = true
            override fun nextBits(bitCount: Int): Int = 0
            override fun nextLong(): Long {
                if (first) {
                    first = false
                    return 0L
                }
                return 7L
            }
        }
        assertEquals(7L, ShuffleSeed.next(zeroFirst))
    }

    @Test
    fun bootstrap_passes_seed_into_engine_shuffle_queue() {
        val queue = (0 until 20).map { item(it) }
        val engineA = buildEngine(seed = 7L)
        val engineA2 = buildEngine(seed = 7L)
        val engineB = buildEngine(seed = 42L)

        engineA.playQueue(queue, 0)
        engineA2.playQueue(queue, 0)
        engineB.playQueue(queue, 0)
        engineA.next()
        engineA2.next()
        engineB.next()

        assertEquals(engineA.snapshot().current?.id, engineA2.snapshot().current?.id)
        assertNotEquals(engineA.snapshot().current?.id, engineB.snapshot().current?.id)
        assertEquals(PlayMode.SHUFFLE, engineA.snapshot().mode)
    }

    @Test
    fun metadata_update_is_visible_in_snapshot_and_persisted_session() {
        val fake = StubBackend()
        val sessions = ArrayList<SessionState>()
        val engine = PlaybackEngineBootstrap.build(
            backend = fake,
            settings = Settings(playMode = PlayMode.SEQUENTIAL),
            seed = 7L,
            clockMs = { now },
            wallClockMs = { now },
            sessionWriter = SessionWriter { session, onResult ->
                sessions.add(session)
                onResult(true)
            },
            recordHistory = HistoryRecorder { _, _, onResult -> onResult(true) },
            initialHistoryTop = null,
            onEvent = {},
        )
        engine.playQueue(listOf(item(0), item(1)), 0)
        engine.tick()
        val savesBefore = sessions.size

        assertTrue(engine.updateTrackMetadata("track-0", "Saved Title", "Saved Artist", "Saved Album"))
        engine.tick()

        assertEquals("Saved Title", engine.snapshot().current?.title)
        assertEquals("Saved Artist", engine.snapshot().current?.artist)
        assertEquals("Saved Album", engine.snapshot().current?.album)
        assertEquals(savesBefore + 1, sessions.size)
        val persisted = sessions.last().queue.first { it.id == "track-0" }
        assertEquals("Saved Title", persisted.title)
        assertEquals("Saved Artist", persisted.artist)
        assertEquals("Saved Album", persisted.album)
    }
}
