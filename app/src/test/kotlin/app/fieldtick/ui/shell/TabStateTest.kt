package app.fieldtick.ui.shell

import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import app.fieldtick.ui.nav.AppNavigator
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.Tab
import app.fieldtick.ui.nav.rememberAppNavigator
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sub-pages keep their ViewModel across tab switches and lose it only when popped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class TabStateTest {
    @get:Rule val compose = createComposeRule()

    class CounterVm : ViewModel() {
        var cleared = false
        override fun onCleared() { cleared = true }
    }

    @Test
    fun `sub-page ViewModel survives tab switches and is cleared when popped`() {
        lateinit var nav: AppNavigator
        val seen = mutableListOf<CounterVm>()
        compose.setContent {
            nav = rememberAppNavigator()
            val provider = remember {
                entryProvider<Route>(fallback = { key -> NavEntry(key) { Text(key.toString()) } }) {
                    entry<Route.Device> {
                        val vm = viewModel { CounterVm() }
                        if (seen.lastOrNull() !== vm) seen += vm
                        Text("device")
                    }
                }
            }
            NavDisplay(entries = rememberShownEntries(nav, provider), onBack = { nav.back() })
        }
        compose.runOnIdle { nav.navigateIn(Tab.SETTINGS, Route.Device) }
        compose.waitForIdle()
        val first = seen.single()
        compose.runOnIdle { nav.selectTab(Tab.MAP) }
        compose.waitForIdle()
        compose.runOnIdle { nav.selectTab(Tab.SETTINGS) }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Device)
        assertThat(seen.last()).isSameInstanceAs(first)
        assertThat(first.cleared).isFalse()
        compose.runOnIdle { nav.back() }
        compose.waitForIdle()
        assertThat(nav.current).isEqualTo(Route.Settings)
        assertThat(first.cleared).isTrue()
    }

    @Test
    fun `records destinations replace the records sub-stack`() {
        lateinit var nav: AppNavigator
        compose.setContent {
            nav = rememberAppNavigator()
            Text("test")
        }
        compose.runOnIdle {
            nav.navigateIn(Tab.FINDS, Route.FindDetail(1))
            nav.navigateToRecords(Route.Sessions)
            assertThat(nav.current).isEqualTo(Route.Sessions)
            nav.navigateToRecords(Route.RockRanking)
            assertThat(nav.current).isEqualTo(Route.RockRanking)
            nav.navigateToRecords(Route.Finds)
            assertThat(nav.current).isEqualTo(Route.Finds)
            assertThat(nav.stackOf(Tab.FINDS)).containsExactly(Route.Finds)
        }
    }
}
