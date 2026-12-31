package com.janeluo.tuneunseal.ui

internal enum class TopLevelNavPlan {
    /** Target top-level destination was on the back stack: it was popped to. */
    POP_TO_TARGET,

    /** Target was not on the back stack: navigate and clear child stacks (no restore). */
    NAVIGATE_CLEARING_CHILD_STACK,
}

/**
 * Decides how a top-level navigation (Home / Library / Settings, empty-state
 * "Go to local music", BackHandler) should proceed.
 *
 * [popBackStack] performs `NavController.popBackStack(route, inclusive = false)`
 * and returns true when the target was already on the back stack. Pop-to-target
 * discards child pages (Player/Queue/Favorites) above the target. When the
 * target is absent, the caller navigates with `popUpTo(start) { saveState = false }`,
 * `launchSingleTop = true` and `restoreState = false`, so a stale child stack is
 * never restored on top of the target (which previously made the action look
 * like a no-op).
 */
internal fun planTopLevelNavigation(
    targetRoute: String,
    popBackStack: (String) -> Boolean,
): TopLevelNavPlan =
    if (popBackStack(targetRoute)) {
        TopLevelNavPlan.POP_TO_TARGET
    } else {
        TopLevelNavPlan.NAVIGATE_CLEARING_CHILD_STACK
    }
