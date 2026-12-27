package app.fieldtick.ui.group

import app.fieldtick.prefs.UiPrefs
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.ui.nav.Route
import app.fieldtick.ui.nav.toRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GroupNavigationTest {
    @Test fun `settings group row opens group home`() {
        assertThat(SettingsDestination.GROUP.toRoute()).isEqualTo(Route.GroupHome)
    }

    @Test fun `group detail routes differ per group`() {
        assertThat(Route.GroupDetail("a")).isNotEqualTo(Route.GroupDetail("b"))
        assertThat(Route.GroupInvite("a")).isNotEqualTo(Route.GroupDetail("a"))
    }

    @Test fun `ui prefs round trip the group settings and keep opt-in defaults`() {
        val s = UiPrefs().toGroupSettings()
        assertThat(s.notifyMemberAlarms).isFalse()
        assertThat(s.mirrorToWatch).isFalse()
        assertThat(s.autoShareFinds).isTrue()
        val changed = UiPrefs().withGroupSettings(s.copy(displayName = "Alex", notifyMemberAlarms = true, transportNearby = false))
        assertThat(changed.groupDisplayName).isEqualTo("Alex")
        assertThat(changed.toGroupSettings().notifyMemberAlarms).isTrue()
        assertThat(changed.toGroupSettings().transportNearby).isFalse()
    }
}
