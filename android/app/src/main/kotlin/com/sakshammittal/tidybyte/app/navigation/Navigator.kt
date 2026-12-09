package com.sakshammittal.tidybyte.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * Changes [state] for tab taps, pushes, back and deep links (iOS `AppNavigation`). Deep links except
 * Activity go through [gate]: while a swipe session holds unconfirmed marks, a link is parked and the
 * session shows its exit dialog (PRD §2.5, §7).
 */
class Navigator(val state: NavigationState, private val gate: SessionGate) {
    /**
     * A tab tap. It is an explicit destination, so it drops a parked link. Away from a swipe session with unconfirmed
     * marks it opens the session's exit dialog instead (SAFE-15); the user stays on the session's tab.
     */
    fun select(tab: Tab) {
        gate.clearParked()
        val session = gate.active
        if (tab != state.selected && session?.needsDeletionDecision == true && state.currentStack.any { it is Route.SwipeSession }) {
            session.requestDeletionReview()
            return
        }
        state.selected = tab
    }

    fun push(route: Route) {
        state.currentStack.add(route)
    }

    /** Back: pops within the tab; at another tab's root it returns to Swipe. Then replays a parked link if it may. */
    fun pop() {
        val stack = state.currentStack
        if (stack.size > 1) {
            stack.removeAt(stack.lastIndex)
        } else if (state.selected != Tab.Swipe) {
            state.selected = Tab.Swipe
        }
        replayParked()
    }

    /**
     * Opens [link], replacing the target tab's stack as iOS does. Links that leave the Swipe tab's session
     * also reset that stack (iOS `requestSwipeDismissal`); the gate has already confirmed nothing is pending.
     */
    fun handle(link: DeepLink) {
        // Activity is not gated (iOS AppNavigation.showActivity): it replaces only the Storage stack, which
        // never hosts a swipe session, so no unconfirmed mark is lost.
        if (link != DeepLink.Activity && gate.parkIfNeeded(link)) {
            // The exit dialog belongs to the session's screen: show the tab that hosts it.
            Tab.entries.firstOrNull { tab -> state.stacks.getValue(tab).any { it is Route.SwipeSession } }
                ?.let { state.selected = it }
            return
        }
        when (link) {
            DeepLink.Storage -> {
                reset(Tab.Swipe)
                reset(Tab.Cleanup)
                reset(Tab.Storage)
                state.selected = Tab.Storage
            }
            DeepLink.Activity -> {
                reset(Tab.Storage, Route.Activity)
                state.selected = Tab.Storage
            }
            DeepLink.Swipe -> {
                reset(Tab.Swipe)
                reset(Tab.Cleanup)
                state.selected = Tab.Swipe
            }
            DeepLink.CleanupHome -> {
                reset(Tab.Swipe)
                reset(Tab.Cleanup)
                state.selected = Tab.Cleanup
            }
            is DeepLink.Tool -> {
                reset(Tab.Swipe)
                reset(Tab.Cleanup, Route.Tool(link.tool))
                state.selected = Tab.Cleanup
            }
        }
    }

    /**
     * Opens the parked link once no session holds unconfirmed marks; else does nothing. [pop] calls it; the swipe
     * session calls it when its marks resolve and it stays on screen (AND-18).
     */
    fun replayParked() {
        gate.takeParked()?.let(::handle)
    }

    /** Leaves the tab's root and then [pushed]. A stack that already matches is left alone, so its screens keep their state. */
    private fun reset(tab: Tab, vararg pushed: Route) {
        val stack = state.stacks.getValue(tab)
        if (stack.drop(1) == pushed.toList()) return
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.addAll(pushed)
    }
}

@Composable
fun rememberNavigator(gate: SessionGate): Navigator {
    val state = rememberNavigationState()
    return remember(state, gate) { Navigator(state, gate) }
}
