package app.fieldtick.ui.pip

import android.content.Intent
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The launch guard ([PipSupport.launchFlags]): while auto-enter is armed, an activity the app starts itself in another
 * task (system settings, a browser, a navigation app) must not count as the user leaving, or Android 13+ would shrink the
 * app into picture-in-picture. Only Home and Recents should. Never on Android 12/12L, where the flag would not help (12)
 * or would make every launch shrink the app (12L).
 */
class PipLaunchFlagsTest {
    private val noUserAction = Intent.FLAG_ACTIVITY_NO_USER_ACTION
    private val t = 33 // Android 13
    private val sl = 32 // Android 12L
    private val s = 31 // Android 12

    @Test fun `armed adds no-user-action from Android 13`() {
        for (sdk in listOf(t, 34, 35, 36, 37)) {
            assertThat(PipSupport.launchFlags(0, armed = true, sdk = sdk)).isEqualTo(noUserAction)
        }
    }

    @Test fun `not armed leaves the flags alone`() {
        assertThat(PipSupport.launchFlags(0, armed = false, sdk = t)).isEqualTo(0)
        val some = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        assertThat(PipSupport.launchFlags(some, armed = false, sdk = 35)).isEqualTo(some)
    }

    @Test fun `never on Android 12 and 12L, armed or not`() {
        for (sdk in listOf(s, sl)) {
            assertThat(PipSupport.launchFlags(0, armed = true, sdk = sdk)).isEqualTo(0)
            assertThat(PipSupport.launchFlags(Intent.FLAG_ACTIVITY_NEW_TASK, armed = true, sdk = sdk)).isEqualTo(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    @Test fun `armed keeps every flag the caller set`() {
        val some = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        val out = PipSupport.launchFlags(some, armed = true, sdk = 35)
        assertThat(out and some).isEqualTo(some)
        assertThat(out and noUserAction).isEqualTo(noUserAction)
        assertThat(out and (some or noUserAction).inv()).isEqualTo(0)
    }

    @Test fun `already marked stays marked`() {
        for (sdk in listOf(s, sl, t, 35)) {
            assertThat(PipSupport.launchFlags(noUserAction, armed = true, sdk = sdk)).isEqualTo(noUserAction)
            assertThat(PipSupport.launchFlags(noUserAction, armed = false, sdk = sdk)).isEqualTo(noUserAction)
        }
    }
}
