package com.sakshammittal.tidybyte.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator

/**
 * The selected tab and one back stack per tab (nav3-recipes "multiple back stacks"). Both survive
 * configuration changes and process death.
 */
class NavigationState(selected: MutableState<Tab>, val stacks: Map<Tab, NavBackStack<NavKey>>) {
    var selected: Tab by selected

    val currentStack: NavBackStack<NavKey> get() = stacks.getValue(selected)

    /** Swipe sits under every other tab, so back at another tab's root returns to Swipe, then leaves the app. */
    val tabsInUse: List<Tab> get() = if (selected == Tab.Swipe) listOf(Tab.Swipe) else listOf(Tab.Swipe, selected)
}

@Composable
fun rememberNavigationState(): NavigationState {
    val selected = rememberSaveable { mutableStateOf(Tab.Swipe) }
    val stacks = Tab.entries.associateWith { rememberNavBackStack(it.root) }
    return remember { NavigationState(selected, stacks) }
}

/**
 * The entries to show. Each tab decorates its own stack, so a hidden tab keeps its saved state and its
 * ViewModels until its entries are popped.
 */
@Composable
fun NavigationState.toEntries(entryProvider: (NavKey) -> NavEntry<NavKey>): List<NavEntry<NavKey>> {
    val decorated = stacks.mapValues { (_, stack) ->
        rememberDecoratedNavEntries(
            backStack = stack,
            entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(rememberSaveableStateHolder()),
                rememberViewModelStoreNavEntryDecorator(),
            ),
            entryProvider = entryProvider,
        )
    }
    return tabsInUse.flatMap { decorated.getValue(it) }
}
