package app.fieldtick.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** [UiPrefs] persistence: the "Experimental detectors" switch defaults to ON, also for installs that predate it. */
class UiPrefsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun dataStore(scope: kotlinx.coroutines.CoroutineScope, name: String = "ui.preferences_pb") =
        PreferenceDataStoreFactory.create(scope = scope) { File(tmp.root, name) }

    @Test fun `default is on and a pure data class default`() {
        assertThat(UiPrefs().experimentalDetectors).isTrue()
        assertThat(UiPrefs().developerMode).isFalse()
    }

    @Test fun `a fresh store and an install without a stored value both read experimental detectors as on`() = runTest {
        val ds = dataStore(backgroundScope)
        // an older install: only the pre-existing keys are on disk
        ds.edit { it[booleanPreferencesKey("developerMode")] = true; it[booleanPreferencesKey("onboardingDone")] = true }
        val store = UiPrefsStore(ds)
        val p = store.current()
        assertThat(p.experimentalDetectors).isTrue()
        assertThat(p.developerMode).isTrue()
    }

    @Test fun `switching it off persists, is independent of developer mode, and survives other updates`() = runTest {
        val ds = dataStore(backgroundScope)
        val store = UiPrefsStore(ds)
        assertThat(store.current().experimentalDetectors).isTrue()

        store.update { it.copy(experimentalDetectors = false) }
        assertThat(store.current().experimentalDetectors).isFalse()
        assertThat(store.current().developerMode).isFalse()

        // another preference changing must not flip it back to the default
        store.update { it.copy(developerMode = true) }
        assertThat(store.current().experimentalDetectors).isFalse()
        assertThat(store.current().developerMode).isTrue()

        // a second store instance on the same data sees the stored value
        assertThat(UiPrefsStore(ds).current().experimentalDetectors).isFalse()

        store.update { it.copy(experimentalDetectors = true) }
        assertThat(store.current().experimentalDetectors).isTrue()
    }
}
