package app.fieldtick.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The car theme replaced the "Always dark" switch: its stored value carries over (on = dark, off = same as app). */
class CarThemePrefsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun TestScope.store() = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "ui.preferences_pb") }

    @Test fun `default is dark`() = runTest {
        assertThat(UiPrefsStore(store()).prefs.first().carTheme).isEqualTo(CarTheme.DARK)
    }

    @Test fun `always dark off migrates to same as app and the old key is dropped on the next write`() = runTest {
        val ds = store()
        ds.edit { it[booleanPreferencesKey("carAlwaysDark")] = false }
        val prefs = UiPrefsStore(ds)
        assertThat(prefs.prefs.first().carTheme).isEqualTo(CarTheme.AUTO)
        prefs.update { it }
        val stored = ds.data.first().asMap().mapKeys { it.key.name }
        assertThat(stored).doesNotContainKey("carAlwaysDark")
        assertThat(stored["carTheme"]).isEqualTo("auto")
    }

    @Test fun `always dark on migrates to dark`() = runTest {
        val ds = store()
        ds.edit { it[booleanPreferencesKey("carAlwaysDark")] = true }
        assertThat(UiPrefsStore(ds).prefs.first().carTheme).isEqualTo(CarTheme.DARK)
    }

    @Test fun `the light choice persists`() = runTest {
        val prefs = UiPrefsStore(store())
        prefs.update { it.copy(carTheme = CarTheme.LIGHT) }
        assertThat(prefs.prefs.first().carTheme).isEqualTo(CarTheme.LIGHT)
    }
}
