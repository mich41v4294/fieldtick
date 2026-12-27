package app.fieldtick.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The check-source preferences persist, survive other updates and default as the settings registry says. */
class CheckSourcePrefsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `defaults and persistence`() = runTest {
        val ds = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "ui.preferences_pb") }
        val store = UiPrefsStore(ds)
        val d = store.current()
        assertThat(d.checkSourceTargetPercent).isEqualTo(3f)
        assertThat(d.checkSourceMaxMinutes).isEqualTo(10)
        assertThat(d.checkSourceReferenceRuns).isEqualTo(3)
        assertThat(d.checkSourceDriftPercent).isEqualTo(10)
        assertThat(d.checkSourceDriftSigma).isEqualTo(3f)
        assertThat(d.checkSourceReminder).isFalse() // opt-in
        assertThat(d.checkSourceReminderDays).isEqualTo(30)
        assertThat(d.checkSourceReminderLast).isEqualTo(0L)

        store.update { it.copy(checkSourceTargetPercent = 2.5f, checkSourceReminder = true, checkSourceReminderDays = 14, checkSourceReminderLast = 1_700_000_000_000L) }
        store.update { it.copy(developerMode = true) }
        val p = UiPrefsStore(ds).current()
        assertThat(p.checkSourceTargetPercent).isEqualTo(2.5f)
        assertThat(p.checkSourceReminder).isTrue()
        assertThat(p.checkSourceReminderDays).isEqualTo(14)
        assertThat(p.checkSourceReminderLast).isEqualTo(1_700_000_000_000L)
        assertThat(p.developerMode).isTrue()
    }
}
