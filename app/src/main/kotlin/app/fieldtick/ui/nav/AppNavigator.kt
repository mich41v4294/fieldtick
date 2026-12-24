package app.fieldtick.ui.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack

/**
 * One back stack per top-level tab (each saved across configuration changes and process death) plus
 * the selected tab.
 *
 * The displayed stack is the Live root followed by the selected tab's stack, so system back walks the
 * tab's own pages, then returns to Live (the home screen), then leaves the app. Re-selecting the
 * current tab pops it to its root. Switching tabs keeps each tab's sub-pages.
 */
@Stable
class AppNavigator internal constructor(
    private val stacks: Map<Tab, NavBackStack<NavKey>>,
    initialTab: Tab,
    private val onTabChanged: (Tab) -> Unit,
) {
    var tab: Tab by mutableStateOf(initialTab)
        private set

    /** Kind of the last change (picks the transition: tab switches cross-fade, pages slide). */
    var lastAction: NavAction = NavAction.PUSH
        private set

    private fun switchTo(target: Tab) {
        lastAction = NavAction.TAB
        tab = target
        onTabChanged(target)
    }

    /** The stack to render (oldest first). Never empty. */
    val backStack: List<Route>
        get() {
            val current = stacks.getValue(tab).filterIsInstance<Route>()
            return if (tab == Tab.LIVE) current else stacks.getValue(Tab.LIVE).filterIsInstance<Route>().take(1) + current
        }

    val current: Route get() = backStack.last()

    /** The saved stack of [t] (its own pages only). */
    fun stackOf(t: Tab): List<Route> = stacks.getValue(t).filterIsInstance<Route>()

    /** Selects [target]; selecting the current tab again returns it to its root. */
    fun selectTab(target: Tab) {
        if (target == tab) {
            lastAction = NavAction.POP
            popToRoot(target)
        } else {
            switchTo(target)
        }
    }

    /** Pushes [route] on the current tab (a tab root switches tabs instead). No-op if it is already on top. */
    fun navigate(route: Route) {
        Tab.entries.firstOrNull { it.root == route }?.let { selectTab(it); popToRoot(it); return }
        val stack = stacks.getValue(tab)
        if (stack.lastOrNull() != route) {
            lastAction = NavAction.PUSH
            stack.add(route)
        }
    }

    /** Switches to [target] and shows [route] on top of its root (deep links, cross-tab jumps). */
    fun navigateIn(target: Tab, route: Route) {
        val switching = tab != target
        if (switching) {
            // A jump from another tab shows the route right on top of the target's root.
            popToRoot(target)
            switchTo(target)
        }
        if (route == target.root) popToRoot(target) else navigate(route)
        if (switching) lastAction = NavAction.TAB
    }

    /**
     * Selects one of the peer destinations in the records area. Unlike a normal push, choosing a
     * destination replaces the records sub-stack instead of accumulating Finds → Sessions → Rocks pages.
     */
    fun navigateToRecords(route: Route) {
        require(route == Route.Finds || route == Route.Sessions || route == Route.RockRanking)
        val switching = tab != Tab.FINDS
        popToRoot(Tab.FINDS)
        if (switching) switchTo(Tab.FINDS)
        if (route != Tab.FINDS.root) navigate(route)
        if (switching) lastAction = NavAction.TAB
    }

    /** Back: pops the current tab's page; at a tab root returns to Live. @return false if nothing to pop (leave the app). */
    fun back(): Boolean {
        val stack = stacks.getValue(tab)
        if (stack.size > 1) {
            lastAction = NavAction.POP
            stack.removeAt(stack.lastIndex)
            return true
        }
        if (tab != Tab.LIVE) {
            switchTo(Tab.LIVE)
            return true
        }
        return false
    }

    /** Pops to the root of the current tab's stack if [route] is on top (screens that close themselves). */
    fun pop(route: Route) {
        val stack = stacks.getValue(tab)
        if (stack.size > 1 && stack.last() == route) {
            lastAction = NavAction.POP
            stack.removeAt(stack.lastIndex)
        }
    }

    fun popToRoot(target: Tab) {
        val stack = stacks.getValue(target)
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (stack.isEmpty()) stack.add(target.root)
    }

    /** Back to Live with every tab at its root (notification tap). */
    fun resetToLive() {
        Tab.entries.forEach(::popToRoot)
        if (tab != Tab.LIVE) switchTo(Tab.LIVE)
    }
}

enum class NavAction { TAB, PUSH, POP }

@Composable
fun rememberAppNavigator(): AppNavigator {
    val live = rememberNavBackStack(Route.Live)
    val map = rememberNavBackStack(Route.Map)
    val finds = rememberNavBackStack(Route.Finds)
    val spectrum = rememberNavBackStack(Route.Spectrum)
    val settings = rememberNavBackStack(Route.Settings)
    var savedTab by rememberSaveable { mutableStateOf(Tab.LIVE) }
    return remember(live, map, finds, spectrum, settings) {
        AppNavigator(
            mapOf(Tab.LIVE to live, Tab.MAP to map, Tab.FINDS to finds, Tab.SPECTRUM to spectrum, Tab.SETTINGS to settings),
            savedTab,
        ) { savedTab = it }
    }
}
