package app.fieldtick.ui.pip

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Android 12/12L ([PipSupport.systemAutoEnter], [PipSupport.enterOnUserLeave]): the system's auto-enter would also fire on
 * the app's own launches into another task, so there the app enters the window itself on Home and never on its own launches.
 */
class PipAndroid12Test {
    @Test fun theSystemAutoEnterIsUsedFromAndroid13Only() {
        assertThat(PipSupport.systemAutoEnter(true, sdk = 31)).isFalse()
        assertThat(PipSupport.systemAutoEnter(true, sdk = 32)).isFalse()
        assertThat(PipSupport.systemAutoEnter(true, sdk = 33)).isTrue()
        assertThat(PipSupport.systemAutoEnter(true, sdk = 37)).isTrue()
        assertThat(PipSupport.systemAutoEnter(false, sdk = 37)).isFalse()
    }

    @Test fun belowAndroid13HomeEntersButTheAppsOwnLaunchesDoNot() {
        assertThat(PipSupport.enterOnUserLeave(armed = true, ownLaunch = false, sdk = 31)).isTrue()
        assertThat(PipSupport.enterOnUserLeave(armed = true, ownLaunch = false, sdk = 32)).isTrue()
        assertThat(PipSupport.enterOnUserLeave(armed = true, ownLaunch = true, sdk = 31)).isFalse()
        assertThat(PipSupport.enterOnUserLeave(armed = false, ownLaunch = false, sdk = 31)).isFalse()
        // From 13 the system's auto-enter handles Home; the hint must not enter a second time.
        assertThat(PipSupport.enterOnUserLeave(armed = true, ownLaunch = false, sdk = 33)).isFalse()
    }
}
