package com.janeluo.tuneunseal.playback

import com.janeluo.tuneunseal.model.PlayMode
import com.janeluo.tuneunseal.model.QueueItem

/** Default deterministic seed used when the caller does not supply one. */
const val DEFAULT_SHUFFLE_SEED: Long = 42L

/**
 * Pure playback queue and play-mode logic.
 *
 * Port of desktop v0.6.1 `crates/tuneunseal-core/src/queue.rs`:
 * - ordered queue + optional current index + injectable deterministic RNG;
 * - `sequential` stops at the end, `repeat_all` wraps, `repeat_one` replays on
 *   natural end but still advances on manual next, `shuffle` never repeats the
 *   current item immediately and keeps a history stack for manual previous;
 * - structural edits (replace/jump/insert/remove/clear/mode change) clear the
 *   shuffle history;
 * - `insertNext` ("play next") allows duplicate items and, on an empty queue,
 *   makes the item the sole current item without starting playback.
 *
 * The RNG is a bit-exact Kotlin port of desktop's xorshift64* so shuffle order
 * matches given the same seed and queue contents.
 */
class PlayQueue(
    mode: PlayMode = PlayMode.SEQUENTIAL,
    seed: Long = DEFAULT_SHUFFLE_SEED,
) {
    private var _items: List<QueueItem> = emptyList()
    private var _current: Int? = null
    private var _mode: PlayMode = mode
    private var rngState: Long = normalizeSeed(seed)
    private val shuffleHistory: MutableList<Int> = ArrayList()

    val items: List<QueueItem> get() = _items
    val len: Int get() = _items.size
    val isEmpty: Boolean get() = _items.isEmpty()
    val currentIndex: Int? get() = _current
    val current: QueueItem? get() = _current?.let { _items.getOrNull(it) }
    val mode: PlayMode get() = _mode

    fun item(index: Int): QueueItem? = _items.getOrNull(index)

    /** Replace the queue content and set the current index. */
    fun replace(items: List<QueueItem>, start: Int) {
        shuffleHistory.clear()
        _items = items.toList()
        _current = if (_items.isEmpty() || start < 0 || start >= _items.size) null else start
    }

    fun setMode(mode: PlayMode) {
        if (_mode != mode) {
            shuffleHistory.clear()
        }
        _mode = mode
    }

    fun setSeed(seed: Long) {
        rngState = normalizeSeed(seed)
    }

    /** Jump to an explicit queue index (used by the UI queue page). */
    fun jump(index: Int): Int? {
        if (index >= 0 && index < _items.size) {
            shuffleHistory.clear()
            _current = index
            return index
        }
        return null
    }

    /**
     * Insert a new item after the current item ("play next").
     *
     * When the queue is empty the item becomes the sole current item; it is
     * not started. Returns the inserted index.
     */
    fun insertNext(item: QueueItem): Int {
        val cur = _current
        if (cur != null) {
            val index = (cur + 1).coerceAtMost(_items.size)
            val next = _items.toMutableList()
            next.add(index, item)
            _items = next
            _current = cur
            shuffleHistory.clear()
            return index
        }
        val wasEmpty = _items.isEmpty()
        val next = _items.toMutableList()
        next.add(item)
        _items = next
        val index = _items.size - 1
        if (wasEmpty) {
            _current = 0
        }
        shuffleHistory.clear()
        return index
    }

    /** Insert a new item at an explicit index (clamped to the queue length). */
    fun insertAt(index: Int, item: QueueItem): Int {
        val target = index.coerceIn(0, _items.size)
        val next = _items.toMutableList()
        next.add(target, item)
        _items = next
        val cur = _current
        if (cur != null && target <= cur) {
            _current = cur + 1
        }
        shuffleHistory.clear()
        return target
    }

    /**
     * Remove the item at [index]. Returns the removed item, or null when the
     * index is out of range. When the current item is removed, the successor
     * becomes current, falling back to the previous item, or null when the
     * queue becomes empty.
     */
    fun removeAt(index: Int): QueueItem? {
        if (index < 0 || index >= _items.size) return null
        val next = _items.toMutableList()
        val removed = next.removeAt(index)
        _items = next
        shuffleHistory.clear()
        val cur = _current
        if (cur != null) {
            _current = when {
                index < cur -> cur - 1
                index == cur && _items.isEmpty() -> null
                index == cur && index < _items.size -> index
                index == cur -> _items.size - 1
                else -> cur
            }
        }
        return removed
    }

    /** Remove every item and clear the current index. */
    fun clear() {
        _items = emptyList()
        _current = null
        shuffleHistory.clear()
    }

    /** Refresh display metadata for every queue item with the given track id. */
    fun updateMetadata(id: String, title: String, artist: String, album: String): Boolean {
        var changed = false
        val next = _items.map { item ->
            if (item.id == id) {
                changed = true
                item.copy(title = title, artist = artist, album = album)
            } else {
                item
            }
        }
        if (changed) {
            _items = next
        }
        return changed
    }

    /** Advance when the current track ends naturally. */
    fun nextForEnd(): Int? {
        val cur = _current ?: return null
        if (_items.isEmpty()) return null
        return when (_mode) {
            PlayMode.SEQUENTIAL -> {
                val next = cur + 1
                if (next < _items.size) {
                    _current = next
                    next
                } else {
                    null
                }
            }
            PlayMode.REPEAT_ALL -> {
                val next = (cur + 1) % _items.size
                _current = next
                next
            }
            PlayMode.REPEAT_ONE -> cur
            PlayMode.SHUFFLE -> {
                val next = randomOther(cur) ?: return null
                shuffleHistory.add(cur)
                _current = next
                next
            }
        }
    }

    /** Manual "next track" action. */
    fun nextManual(): Int? {
        val cur = _current ?: return null
        if (_items.isEmpty()) return null
        return when (_mode) {
            PlayMode.SEQUENTIAL -> {
                val next = cur + 1
                if (next < _items.size) {
                    _current = next
                    next
                } else {
                    null
                }
            }
            PlayMode.REPEAT_ALL, PlayMode.REPEAT_ONE -> {
                val next = (cur + 1) % _items.size
                _current = next
                next
            }
            PlayMode.SHUFFLE -> {
                val next = randomOther(cur) ?: return null
                shuffleHistory.add(cur)
                _current = next
                next
            }
        }
    }

    /** Manual "previous track" action. */
    fun previousManual(): Int? {
        val cur = _current ?: return null
        if (_items.isEmpty()) return null
        return when (_mode) {
            PlayMode.SEQUENTIAL -> {
                if (cur > 0) {
                    _current = cur - 1
                    cur - 1
                } else {
                    null
                }
            }
            PlayMode.REPEAT_ALL, PlayMode.REPEAT_ONE -> {
                val prev = if (cur == 0) _items.size - 1 else cur - 1
                _current = prev
                prev
            }
            PlayMode.SHUFFLE -> {
                val prev = if (shuffleHistory.isNotEmpty()) {
                    shuffleHistory.removeAt(shuffleHistory.size - 1)
                } else {
                    randomOther(cur) ?: return null
                }
                _current = prev
                prev
            }
        }
    }

    private fun randomOther(cur: Int): Int? {
        val len = _items.size
        if (len == 0) return null
        if (len == 1) return cur
        val pick = java.lang.Long.remainderUnsigned(nextRandom(), (len - 1).toLong()).toInt()
        return if (pick >= cur) pick + 1 else pick
    }

    private fun nextRandom(): Long {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        rngState = x
        return x * 0x2545F4914F6CDD1DL // 0x2545_F491_4F6C_DD1D wrapping product
    }

    private fun normalizeSeed(seed: Long): Long =
        if (seed == 0L) -0x61C8864680B583EBL else seed // 0x9E37_79B9_7F4A_7C15

    /** Snapshot helper used by `PlaybackEngine` for session persistence. */
    fun copyState(): QueueState = QueueState(
        items = _items,
        currentIndex = _current,
        mode = _mode,
        shuffleHistorySize = shuffleHistory.size,
    )

    data class QueueState(
        val items: List<QueueItem>,
        val currentIndex: Int?,
        val mode: PlayMode,
        val shuffleHistorySize: Int,
    )
}
