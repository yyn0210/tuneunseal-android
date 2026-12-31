package com.janeluo.tuneunseal.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TopLevelNavigationTest {

    private fun plan(target: String, stack: List<String>): TopLevelNavPlan =
        planTopLevelNavigation(target) { route -> route in stack }

    @Test
    fun go_to_library_from_home_player_stack_navigates_without_restoring_child_stack() {
        assertEquals(
            TopLevelNavPlan.NAVIGATE_CLEARING_CHILD_STACK,
            plan("library", listOf("home", "player")),
        )
    }

    @Test
    fun go_to_library_from_library_player_queue_stack_pops_back_to_library() {
        assertEquals(
            TopLevelNavPlan.POP_TO_TARGET,
            plan("library", listOf("home", "library", "player", "queue")),
        )
    }

    @Test
    fun queue_empty_action_from_player_queue_without_library_clears_stack() {
        assertEquals(
            TopLevelNavPlan.NAVIGATE_CLEARING_CHILD_STACK,
            plan("library", listOf("home", "player", "queue")),
        )
    }

    @Test
    fun favorites_go_to_library_pops_back_to_existing_library() {
        assertEquals(
            TopLevelNavPlan.POP_TO_TARGET,
            plan("library", listOf("home", "library", "favorites")),
        )
    }

    @Test
    fun back_from_settings_to_home_pops_existing_start_destination() {
        assertEquals(
            TopLevelNavPlan.POP_TO_TARGET,
            plan("home", listOf("home", "settings")),
        )
    }

    @Test
    fun top_level_target_already_on_top_is_a_pop_noop() {
        assertEquals(
            TopLevelNavPlan.POP_TO_TARGET,
            plan("library", listOf("home", "library")),
        )
    }

    @Test
    fun target_is_passed_to_pop_back_stack_unchanged() {
        val seen = ArrayList<String>()
        planTopLevelNavigation("library") { route ->
            seen.add(route)
            false
        }
        assertEquals(listOf("library"), seen)
    }
}
