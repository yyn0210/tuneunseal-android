package com.janeluo.tuneunseal.ui

/** What a top-level navigation request did. */
internal enum class TopLevelNavPlan {
    /** Current destination already is the target top-level route: nothing changed. */
    NO_OP_ALREADY_ON_TOP,

    /** Target was on the back stack below the current page and was popped to. */
    POP_TO_TARGET,

    /** Target was not on the back stack: navigated, restoring target state, clearing restored child pages. */
    NAVIGATE_RESTORING_SAVED_STATE,
}

/**
 * Minimal navigation surface used by [navigateTopLevel], implemented over
 * `NavHostController` in the app shell and over a faithful fake in JVM tests.
 */
internal interface TopLevelNavHost {
    val currentRoute: String?

    /** `NavController.popBackStack(route, inclusive, saveState)`. */
    fun popBackStack(route: String, inclusive: Boolean, saveState: Boolean): Boolean

    /**
     * `NavController.navigate(route)` with
     * `popUpTo(start) { saveState = true }`, `launchSingleTop = true` and
     * `restoreState = restoreState`.
     */
    fun navigateTopLevel(route: String, restoreState: Boolean)

    /** Pops child pages restored above [route] while keeping [route]'s entry/state. */
    fun popRestoredChildPagesAbove(route: String): Boolean
}

/**
 * Decides and performs a top-level navigation (Home / Library / Settings,
 * empty-state "Go to local music", BackHandler).
 *
 * Semantics aligned with real Navigation 2.9.8 `NavController`:
 * - target already current: no-op. Repeating the current tab must not rebuild
 *   the page or reset `rememberSaveable`/scroll state. (A real
 *   `popBackStack(topRoute, inclusive = false)` returns false for a
 *   top-of-stack target, so this case is checked before popping.)
 * - target present lower on the back stack: `popBackStack(target,
 *   inclusive = false, saveState = target == startRoute)` drops child pages
 *   (Player/Queue/Favorites/detail) above the target while keeping the target
 *   entry and its state. `saveState` is enabled only when popping back to the
 *   start destination (Home), which saves the other top-level tab's state so
 *   a later round-trip restores it; for a non-start target the pages above it
 *   are child pages and are discarded, not saved under the target.
 * - target absent: `navigate` with `popUpTo(start) { saveState = true }`,
 *   `launchSingleTop = true` and `restoreState = true` (except the start
 *   destination itself) saves the current tab's state and restores the
 *   target's saved state. Restoring a top-level destination can bring back
 *   child pages that were saved above it; those are popped afterwards so the
 *   action always lands on the top-level page while its own state survives.
 */
internal fun navigateTopLevel(
    targetRoute: String,
    startRoute: String,
    host: TopLevelNavHost,
): TopLevelNavPlan {
    if (host.currentRoute == targetRoute) return TopLevelNavPlan.NO_OP_ALREADY_ON_TOP
    val popped = host.popBackStack(
        route = targetRoute,
        inclusive = false,
        saveState = targetRoute == startRoute,
    )
    if (popped) return TopLevelNavPlan.POP_TO_TARGET
    host.navigateTopLevel(
        route = targetRoute,
        restoreState = targetRoute != startRoute,
    )
    if (host.currentRoute != targetRoute) {
        host.popRestoredChildPagesAbove(targetRoute)
    }
    return TopLevelNavPlan.NAVIGATE_RESTORING_SAVED_STATE
}
