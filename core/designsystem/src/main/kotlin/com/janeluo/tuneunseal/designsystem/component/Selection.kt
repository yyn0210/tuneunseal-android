package com.janeluo.tuneunseal.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/** Reusable multi-select state for track lists (ids kept in selection order). */
@Stable
class TrackSelectionState(initialSelectedIds: Set<String> = emptySet()) {
    var selectedIds by mutableStateOf<Set<String>>(initialSelectedIds)
        private set

    val isActive: Boolean get() = selectedIds.isNotEmpty()

    fun isSelected(id: String): Boolean = id in selectedIds

    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun select(ids: Collection<String>) {
        selectedIds = ids.toSet()
    }

    /**
     * Drop ids that no longer exist in the current list (e.g. after a batch
     * favorite removal). When every id is gone the selection exits itself.
     */
    fun retain(validIds: Set<String>) {
        if (selectedIds.isEmpty()) return
        val kept = selectedIds.filterTo(LinkedHashSet()) { it in validIds }
        if (kept.size != selectedIds.size) selectedIds = kept
    }

    fun clear() {
        selectedIds = emptySet()
    }

    internal companion object {
        val Saver = listSaver<TrackSelectionState, String>(
            save = { it.selectedIds.toList() },
            restore = { TrackSelectionState(it.toSet()) },
        )
    }
}

/** Selection state survives configuration changes (rotation) via [rememberSaveable]. */
@Composable
fun rememberTrackSelectionState(): TrackSelectionState =
    rememberSaveable(saver = TrackSelectionState.Saver) { TrackSelectionState() }
