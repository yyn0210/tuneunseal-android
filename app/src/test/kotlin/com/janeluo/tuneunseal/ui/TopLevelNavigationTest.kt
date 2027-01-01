package com.janeluo.tuneunseal.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TopLevelNavigationTest {

    private data class Entry(val route: String, val token: String)

    /**
     * Faithful model of the Navigation 2.9.8 `NavController` operations used
     * by [navigateTopLevel]:
     * - `popBackStack(route, inclusive = false)` returns false when `route` is
     *   already the top of the stack (no pop is performed);
     * - popping with `saveState = true` stores the popped entries in
     *   `savedStacks` keyed through `backStackMap` for each destination;
     * - `navigate(route) { popUpTo(start) { saveState = true }; launchSingleTop;
     *   restoreState }` saves entries above `start`, restores a previously
     *   saved stack when one is mapped for `route`, otherwise pushes a new
     *   entry with fresh state.
     */
    private class FakeTopLevelNavHost(
        private val startRoute: String = "home",
    ) : TopLevelNavHost {
        private val routeVisits = HashMap<String, Int>()
        val backQueue = ArrayDeque<Entry>().apply {
            addLast(Entry(startRoute, newToken(startRoute)))
        }
        private val backStackMap = HashMap<String, String>()
        private val backStackStates = HashMap<String, List<Entry>>()
        private var nextStateId = 0

        var popBackStackCalls = 0
        var navigateCalls = 0
        var popRestoredCalls = 0

        override val currentRoute: String?
            get() = backQueue.lastOrNull()?.route

        val routes: List<String> get() = backQueue.map { it.route }

        fun tokenOf(route: String): String? =
            backQueue.lastOrNull { it.route == route }?.token

        /** Simulates a regular (non-top-level) navigation to a child page. */
        fun pushChild(route: String) {
            backQueue.addLast(Entry(route, newToken(route)))
        }

        override fun popBackStack(route: String, inclusive: Boolean, saveState: Boolean): Boolean {
            popBackStackCalls += 1
            return popBackStackInternal(route, inclusive, saveState)
        }

        private fun popBackStackInternal(
            route: String,
            inclusive: Boolean,
            saveState: Boolean,
        ): Boolean {
            val index = backQueue.indexOfLast { it.route == route }
            if (index < 0) return false
            // Real NavController: a top-of-stack target with inclusive=false
            // produces no pop operation and returns false.
            if (!inclusive && index == backQueue.lastIndex) return false
            val popped = if (inclusive) {
                backQueue.subList(index, backQueue.size).toList()
            } else {
                backQueue.subList(index + 1, backQueue.size).toList()
            }
            val keep = if (inclusive) index else index + 1
            while (backQueue.size > keep) backQueue.removeLast()
            if (saveState && popped.isNotEmpty()) {
                savePopped(targetRoute = route, popped = popped)
            }
            return true
        }

        private fun savePopped(targetRoute: String, popped: List<Entry>) {
            val id = "saved-${nextStateId++}"
            if (!backStackMap.containsKey(targetRoute)) {
                backStackMap[targetRoute] = id
            }
            val first = popped.first()
            if (!backStackMap.containsKey(first.route)) {
                backStackMap[first.route] = id
            }
            if (backStackMap.values.contains(id)) {
                backStackStates[id] = popped
            }
        }

        override fun navigateTopLevel(route: String, restoreState: Boolean) {
            navigateCalls += 1
            val startIndex = backQueue.indexOfLast { it.route == startRoute }
            if (startIndex >= 0 && startIndex < backQueue.lastIndex) {
                val popped = backQueue.subList(startIndex + 1, backQueue.size).toList()
                while (backQueue.size > startIndex + 1) backQueue.removeLast()
                savePopped(targetRoute = startRoute, popped = popped)
            }
            if (restoreState) {
                val stateId = backStackMap[route]
                if (stateId != null) {
                    backStackMap.values.removeAll { it == stateId }
                    val restored = backStackStates.remove(stateId).orEmpty()
                    backQueue.addAll(restored)
                    return
                }
            }
            if (backQueue.lastOrNull()?.route == route) return
            backQueue.addLast(Entry(route, newToken(route)))
        }

        override fun popRestoredChildPagesAbove(route: String): Boolean {
            popRestoredCalls += 1
            val index = backQueue.indexOfLast { it.route == route }
            if (index < 0 || index == backQueue.lastIndex) return false
            while (backQueue.size > index + 1) backQueue.removeLast()
            return true
        }

        private fun newToken(route: String): String {
            val visit = (routeVisits[route] ?: 0) + 1
            routeVisits[route] = visit
            return "$route#$visit"
        }
    }

    private fun top(fake: FakeTopLevelNavHost, route: String): TopLevelNavPlan =
        navigateTopLevel(targetRoute = route, startRoute = "home", host = fake)

    @Test
    fun duplicate_current_tab_is_noop_and_preserves_state_without_popping() {
        val fake = FakeTopLevelNavHost()
        assertEquals(TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE, top(fake, "library"))
        val libraryToken = fake.tokenOf("library")
        assertNotNull(libraryToken)
        val popsBefore = fake.popBackStackCalls
        val navBefore = fake.navigateCalls

        assertEquals(TopLevelNavPlan.NO_OP_ALREADY_ON_TOP, top(fake, "library"))

        assertEquals(popsBefore, fake.popBackStackCalls)
        assertEquals(navBefore, fake.navigateCalls)
        assertEquals(listOf("home", "library"), fake.routes)
        assertEquals(libraryToken, fake.tokenOf("library"))
    }

    @Test
    fun top_of_stack_target_returns_false_from_real_semantics_pop_back_stack() {
        val fake = FakeTopLevelNavHost()
        top(fake, "library")
        assertFalse(fake.popBackStack("library", inclusive = false, saveState = false))
        assertEquals(listOf("home", "library"), fake.routes)

        fake.pushChild("player")
        assertTrue(fake.popBackStack("library", inclusive = false, saveState = false))
        assertEquals(listOf("home", "library"), fake.routes)
    }

    @Test
    fun go_to_library_from_home_player_stack_navigates_and_clears_child_pages() {
        val fake = FakeTopLevelNavHost()
        fake.pushChild("player")
        fake.pushChild("queue")
        assertEquals(TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE, top(fake, "library"))
        assertEquals(listOf("home", "library"), fake.routes)
    }

    @Test
    fun queue_empty_action_from_player_queue_without_library_clears_stack() {
        val fake = FakeTopLevelNavHost()
        fake.pushChild("player")
        fake.pushChild("queue")
        assertEquals(TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE, top(fake, "library"))
        assertEquals(listOf("home", "library"), fake.routes)
    }

    @Test
    fun go_to_library_from_library_player_queue_stack_pops_back_preserving_library_state() {
        val fake = FakeTopLevelNavHost()
        top(fake, "library")
        val libraryToken = fake.tokenOf("library")
        fake.pushChild("player")
        fake.pushChild("queue")

        assertEquals(TopLevelNavPlan.POP_TO_TARGET, top(fake, "library"))

        assertEquals(listOf("home", "library"), fake.routes)
        assertEquals(libraryToken, fake.tokenOf("library"))
    }

    @Test
    fun favorites_go_to_library_pops_back_to_existing_library() {
        val fake = FakeTopLevelNavHost()
        top(fake, "library")
        val libraryToken = fake.tokenOf("library")
        fake.pushChild("library/favorites")
        fake.pushChild("library/album/Album")

        assertEquals(TopLevelNavPlan.POP_TO_TARGET, top(fake, "library"))

        assertEquals(listOf("home", "library"), fake.routes)
        assertEquals(libraryToken, fake.tokenOf("library"))
    }

    @Test
    fun back_from_settings_to_home_pops_existing_start_destination() {
        val fake = FakeTopLevelNavHost()
        val homeToken = fake.tokenOf("home")
        top(fake, "settings")
        val settingsToken = fake.tokenOf("settings")
        assertEquals(listOf("home", "settings"), fake.routes)

        assertEquals(TopLevelNavPlan.POP_TO_TARGET, top(fake, "home"))

        assertEquals(listOf("home"), fake.routes)
        assertEquals(homeToken, fake.tokenOf("home"))

        // Settings state was saved when popping back to Home and is restored
        // when returning to Settings.
        assertEquals(TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE, top(fake, "settings"))
        assertEquals(listOf("home", "settings"), fake.routes)
        assertEquals(settingsToken, fake.tokenOf("settings"))
    }

    @Test
    fun home_library_home_library_round_trip_preserves_library_state() {
        val fake = FakeTopLevelNavHost()
        val homeToken = fake.tokenOf("home")
        top(fake, "library")
        val libraryToken = fake.tokenOf("library")

        top(fake, "home")
        assertEquals(listOf("home"), fake.routes)
        assertEquals(homeToken, fake.tokenOf("home"))
        assertNull(fake.tokenOf("library"))

        assertEquals(TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE, top(fake, "library"))
        assertEquals(listOf("home", "library"), fake.routes)
        assertEquals(homeToken, fake.tokenOf("home"))
        assertEquals(libraryToken, fake.tokenOf("library"))
    }

    @Test
    fun tab_round_trip_preserves_each_tabs_state_without_duplicate_entries() {
        val fake = FakeTopLevelNavHost()
        val homeToken = fake.tokenOf("home")
        top(fake, "library")
        val libraryToken = fake.tokenOf("library")
        top(fake, "settings")
        val settingsToken = fake.tokenOf("settings")
        assertEquals(listOf("home", "settings"), fake.routes)

        top(fake, "library")
        assertEquals(listOf("home", "library"), fake.routes)
        assertEquals(libraryToken, fake.tokenOf("library"))

        top(fake, "settings")
        assertEquals(listOf("home", "settings"), fake.routes)
        assertEquals(settingsToken, fake.tokenOf("settings"))

        top(fake, "home")
        assertEquals(listOf("home"), fake.routes)
        assertEquals(homeToken, fake.tokenOf("home"))

        top(fake, "library")
        assertEquals(libraryToken, fake.tokenOf("library"))
    }

    @Test
    fun restoring_library_clears_saved_child_pages_while_preserving_library_state() {
        val fake = FakeTopLevelNavHost()
        top(fake, "library")
        val libraryToken = fake.tokenOf("library")
        fake.pushChild("library/album/Album")
        val albumToken = fake.tokenOf("library/album/Album")
        assertNotNull(albumToken)

        // Switching to Settings saves [library, library/album/Album] above Home.
        assertEquals(TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE, top(fake, "settings"))
        assertEquals(listOf("home", "settings"), fake.routes)

        // Navigating back to Library restores its stack, then clears the
        // restored child page so the action lands on Library itself.
        assertEquals(TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE, top(fake, "library"))
        assertEquals(listOf("home", "library"), fake.routes)
        assertEquals(libraryToken, fake.tokenOf("library"))
        assertNull(fake.tokenOf("library/album/Album"))
        assertTrue(fake.popRestoredCalls > 0)
    }
}
