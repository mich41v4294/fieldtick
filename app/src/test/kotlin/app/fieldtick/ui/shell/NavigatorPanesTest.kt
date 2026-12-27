package app.fieldtick.ui.shell

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createComposeRule
import app.fieldtick.sessions.ui.RecordsTab
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.PaneFamily
import app.fieldtick.ui.nav.PaneRole
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.pane
import app.fieldtick.ui.nav.rememberAppNavigator
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Back stack behaviour of the list-detail pairs: one list, one detail beside it in two panes; pushed pages in one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NavigatorPanesTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var nav: AppNavigator

    private fun start() {
        compose.setContent { nav = rememberAppNavigator(); Text("nav") }
        compose.waitForIdle()
    }

    @Test
    fun `single pane stacks details so back walks through them`() {
        start()
        compose.runOnIdle {
            nav.navigateIn(Tab.RECORDS, Route.Records)
            nav.openDetail(Route.SessionDetail(1))
            nav.openDetail(Route.FindDetail(7))
            assertThat(nav.stackOf(Tab.RECORDS)).containsExactly(Route.Records, Route.SessionDetail(1), Route.FindDetail(7)).inOrder()
            nav.back()
            assertThat(nav.current).isEqualTo(Route.SessionDetail(1))
            nav.back()
            assertThat(nav.current).isEqualTo(Route.Records)
        }
    }

    @Test
    fun `two panes swap the detail so one back returns to the list`() {
        start()
        compose.runOnIdle {
            nav.twoPane = true
            nav.navigateIn(Tab.RECORDS, Route.Records)
            nav.openDetail(Route.SessionDetail(1))
            nav.openDetail(Route.SessionDetail(2))
            nav.openDetail(Route.FindDetail(7))
            assertThat(nav.stackOf(Tab.RECORDS)).containsExactly(Route.Records, Route.FindDetail(7)).inOrder()
            nav.back()
            assertThat(nav.current).isEqualTo(Route.Records)
            // Back at the list pane leaves the tab for Live like any tab root.
            nav.back()
            assertThat(nav.tab).isEqualTo(Tab.LIVE)
        }
    }

    @Test
    fun `selecting the same detail again does not stack it`() {
        start()
        compose.runOnIdle {
            nav.twoPane = true
            nav.navigateIn(Tab.RECORDS, Route.Records)
            nav.openDetail(Route.SessionDetail(1))
            nav.openDetail(Route.SessionDetail(1))
            assertThat(nav.stackOf(Tab.RECORDS)).containsExactly(Route.Records, Route.SessionDetail(1)).inOrder()
        }
    }

    @Test
    fun `settings pages replace each other in two panes but drill-downs still stack`() {
        start()
        compose.runOnIdle {
            nav.twoPane = true
            nav.selectTab(Tab.SETTINGS)
            nav.openDetail(SettingsDestination.DIAGNOSTICS.let { Route.Diagnostics })
            nav.openDetail(Route.Integrations)
            assertThat(nav.stackOf(Tab.SETTINGS)).containsExactly(Route.Settings, Route.Integrations).inOrder()
            nav.navigate(Route.Debug) // a page opened from a page is not a list row: it stacks
            assertThat(nav.stackOf(Tab.SETTINGS)).containsExactly(Route.Settings, Route.Integrations, Route.Debug).inOrder()
        }
    }

    @Test
    fun `group home and its detail are a pair nested on the settings stack`() {
        start()
        compose.runOnIdle {
            nav.twoPane = true
            nav.selectTab(Tab.SETTINGS)
            nav.openDetail(Route.GroupHome)
            nav.openDetail(Route.GroupDetail("a"))
            nav.openDetail(Route.GroupDetail("b"))
            assertThat(nav.stackOf(Tab.SETTINGS)).containsExactly(Route.Settings, Route.GroupHome, Route.GroupDetail("b")).inOrder()
        }
    }

    @Test
    fun `unfolding collapses a chain of details to the last and folding keeps the stack`() {
        start()
        compose.runOnIdle {
            nav.navigateIn(Tab.RECORDS, Route.Records)
            nav.selectRecordsTab(RecordsTab.FINDS)
            nav.openDetail(Route.SessionDetail(1))
            nav.openDetail(Route.FindDetail(2))
            nav.twoPane = true
            assertThat(nav.stackOf(Tab.RECORDS)).containsExactly(Route.Records, Route.FindDetail(2)).inOrder()
            assertThat(nav.recordsTab).isEqualTo(RecordsTab.FINDS)
            nav.twoPane = false
            assertThat(nav.stackOf(Tab.RECORDS)).containsExactly(Route.Records, Route.FindDetail(2)).inOrder()
            assertThat(nav.tab).isEqualTo(Tab.RECORDS)
        }
    }

    @Test
    fun `other tabs keep their stacks while a pair is open`() {
        start()
        compose.runOnIdle {
            nav.twoPane = true
            nav.navigateIn(Tab.SETTINGS, Route.Device)
            nav.navigateIn(Tab.RECORDS, Route.Records)
            nav.openDetail(Route.SessionDetail(3))
            nav.selectTab(Tab.SETTINGS)
            assertThat(nav.current).isEqualTo(Route.Device)
            nav.selectTab(Tab.RECORDS)
            assertThat(nav.current).isEqualTo(Route.SessionDetail(3))
        }
    }

    @Test
    fun `pane specs cover the three pairs and nothing else`() {
        assertThat(Route.Records.pane?.role).isEqualTo(PaneRole.LIST)
        assertThat(Route.SessionDetail(1).pane?.family).isEqualTo(PaneFamily.RECORDS)
        assertThat(Route.FindDetail(1).pane?.role).isEqualTo(PaneRole.DETAIL)
        assertThat(Route.Settings.pane?.family).isEqualTo(PaneFamily.SETTINGS)
        assertThat(Route.SettingsSection(SettingsDestination.SOUND).pane?.role).isEqualTo(PaneRole.DETAIL)
        assertThat(Route.GroupHome.pane?.family).isEqualTo(PaneFamily.GROUP)
        assertThat(Route.GroupDetail("x").pane?.role).isEqualTo(PaneRole.DETAIL)
        for (r in listOf(Route.Live, Route.Map, Route.Spectrum, Route.ScanLabel, Route.RockWizard, Route.ImportHub, Route.SpectrumList)) {
            assertThat(r.pane).isNull()
        }
    }
}
