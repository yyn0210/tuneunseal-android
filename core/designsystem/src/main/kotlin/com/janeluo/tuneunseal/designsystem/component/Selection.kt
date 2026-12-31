package com.janeluo.tuneunseal.designsystem.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Reusable multi-select state for track lists (ids kept in selection order). */
@Stable
class TrackSelectionState {
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
        private set

    val isActive: Boolean get() = selectedIds.isNotEmpty()

    fun isSelected(id: String): Boolean = id in selectedIds

    fun toggle(id: String) {
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun select(ids: Collection<String>) {
        selectedIds = ids.toSet()
    }

    fun clear() {
        selectedIds = emptySet()
    }
}

@Composable
fun rememberTrackSelectionState(): TrackSelectionState = remember { TrackSelectionState() }
