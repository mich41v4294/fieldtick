package app.fieldtick.ui.live

import android.app.Application
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * e2e #11: a visibility choice made in the "Find saved" snackbar's menu was lost when the snackbar timed out with the menu open.
 * The snackbar is now timed by its content and waits while the menu is open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class FindSavedSnackbarTimeoutTest {
    @get:Rule val rule = createComposeRule()

    private class Data(override val visuals: SnackbarVisuals) : SnackbarData {
        var dismissed = 0
        override fun performAction() {}
        override fun dismiss() { dismissed++ }
    }

    /** A state change from the test thread, recomposed in the next frame (the paused clock does not do that by itself). */
    private fun set(change: () -> Unit) {
        rule.runOnUiThread { change(); androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }
        rule.mainClock.advanceTimeByFrame()
    }

    @Test fun theHostNeverTimesItOutItsContentDoes() {
        assertThat(FindSavedVisuals("Find #1 saved", 1).duration).isEqualTo(SnackbarDuration.Indefinite)
    }

    @Test fun itStaysWhileTheMenuIsOpenAndGoesAfterItCloses() {
        val data = Data(FindSavedVisuals("Find #1 saved", 1))
        var menuOpen by mutableStateOf(false)
        rule.mainClock.autoAdvance = false
        rule.setContent { SnackbarAutoDismiss(data, paused = menuOpen) }
        rule.mainClock.advanceTimeBy(3_000)
        set { menuOpen = true }
        // far past the normal timeout: the menu is still open, so the snackbar stays
        rule.mainClock.advanceTimeBy(60_000)
        assertThat(data.dismissed).isEqualTo(0)
        set { menuOpen = false }
        rule.mainClock.advanceTimeBy(FIND_SAVED_TIMEOUT_MS - 1_000)
        assertThat(data.dismissed).isEqualTo(0)
        rule.mainClock.advanceTimeBy(2_000)
        assertThat(data.dismissed).isEqualTo(1)
    }

    @Test fun withoutTheMenuItTimesOutLikeALongSnackbar() {
        val data = Data(FindSavedVisuals("Find #1 saved", 1))
        rule.mainClock.autoAdvance = false
        rule.setContent { SnackbarAutoDismiss(data, paused = false) }
        rule.mainClock.advanceTimeBy(FIND_SAVED_TIMEOUT_MS - 1_000)
        assertThat(data.dismissed).isEqualTo(0)
        rule.mainClock.advanceTimeBy(2_000)
        assertThat(data.dismissed).isEqualTo(1)
    }
}
