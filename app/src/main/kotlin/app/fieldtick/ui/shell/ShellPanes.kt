@file:OptIn(ExperimentalMaterial3AdaptiveApi::class)

package app.fieldtick.ui.shell

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldScope
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.navigation3.runtime.NavEntry
import app.fieldtick.R
import app.fieldtick.designsystem.FtEmptyState
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.PaneFamily
import app.fieldtick.ui.nav.PaneRole
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.pane
import app.fieldtick.sessions.ui.RecordsTab

/**
 * Marks the entries of the list-detail pairs (see [pane]) for `ListDetailSceneStrategy`: in a wide window a list entry
 * and the detail entry above it share one scaffold; in a narrow window the strategy steps aside and every entry stays
 * a full-screen page. Entries of other routes are returned as they are.
 */
internal fun withPaneMetadata(nav: AppNavigator, provider: (Route) -> NavEntry<Route>): (Route) -> NavEntry<Route> = { key ->
    val entry = provider(key)
    val spec = key.pane
    if (spec == null) {
        entry
    } else {
        val meta = when (spec.role) {
            PaneRole.LIST -> ListDetailSceneStrategy.listPane(spec.family.name, detailPlaceholder = { DetailPlaceholder(spec.family, nav) })
            PaneRole.DETAIL -> ListDetailSceneStrategy.detailPane(spec.family.name)
        }
        NavEntry(key, entry.contentKey, entry.metadata + meta) { entry.Content() }
    }
}

/** The detail pane's content while nothing is selected next to a list. */
@Suppress("UnusedReceiverParameter")
@Composable
internal fun ThreePaneScaffoldScope.DetailPlaceholder(family: PaneFamily, nav: AppNavigator) {
    val (title, icon) = when (family) {
        PaneFamily.RECORDS ->
            stringResource(if (nav.recordsTab == RecordsTab.SESSIONS) R.string.ft_pane_pick_session else R.string.ft_pane_pick_find) to Icons.Rounded.Diamond
        PaneFamily.SETTINGS -> stringResource(R.string.ft_pane_pick_setting) to Icons.Rounded.Settings
        PaneFamily.GROUP -> stringResource(R.string.ft_pane_pick_group) to Icons.Rounded.Groups
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            FtEmptyState(title = title, icon = icon)
        }
    }
}

/**
 * Hardware-keyboard shortcuts for the shell (tablets, Chromebooks, desktop mode, a keyboard on a foldable):
 * Ctrl/Meta+1..5 switch tab, Ctrl/Meta+comma opens Settings, Alt+Left goes back, Escape closes the open page.
 * The root takes focus when nothing else has it, so the shortcuts work before the first Tab press.
 */
@Composable
internal fun Modifier.shellKeyboardShortcuts(nav: AppNavigator): Modifier {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    return this
        .focusRequester(focus)
        .focusable()
        .onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            val command = event.isCtrlPressed || event.isMetaPressed
            val tab = tabForShortcut(event.key)
            when {
                command && tab != null -> { nav.selectTab(tab); true }
                command && event.key == Key.Comma -> { nav.selectTab(Tab.SETTINGS); true }
                event.isAltPressed && event.key == Key.DirectionLeft -> nav.back()
                event.key == Key.Escape && nav.stackOf(nav.tab).size > 1 -> nav.back()
                else -> false
            }
        }
}

/** Ctrl/Meta + digit → tab (1 = Live … 5 = Settings, the bar's order). */
internal fun tabForShortcut(key: Key): Tab? = when (key) {
    Key.One -> Tab.entries.getOrNull(0)
    Key.Two -> Tab.entries.getOrNull(1)
    Key.Three -> Tab.entries.getOrNull(2)
    Key.Four -> Tab.entries.getOrNull(3)
    Key.Five -> Tab.entries.getOrNull(4)
    else -> null
}
