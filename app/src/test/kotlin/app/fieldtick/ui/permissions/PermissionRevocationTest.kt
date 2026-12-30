package app.fieldtick.ui.permissions

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.Manifest
import android.app.Application
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Permissions turned off in the system settings while the app is away: the pure rule and the real permission state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PermissionRevocationTest {
    private val application get() = RuntimeEnvironment.getApplication()
    private val location = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

    @Before fun clean() {
        PermissionWatch.reset()
        SharedPreferencesKeyValueStore.open(application, PrefsFiles.JIT_PERMISSIONS).clear(commit = true)
    }

    private fun status(vararg granted: JitFeature): (JitFeature) -> PermissionStatus =
        { f -> if (f in granted) PermissionStatus.GRANTED else PermissionStatus.DENIED }

    // ---- pure rule ----------------------------------------------------------------------------

    @Test fun grantedThenGoneIsRevoked() {
        val first = PermissionRevocation.update(PermissionRevocation.Snapshot(), status(JitFeature.LOCATION, JitFeature.CAMERA))
        assertThat(first.revoked).isEmpty()
        val next = PermissionRevocation.update(first, status(JitFeature.CAMERA))
        assertThat(next.revoked).containsExactly(JitFeature.LOCATION)
        assertThat(next.granted).containsExactly(JitFeature.CAMERA)
    }

    @Test fun neverGrantedIsNotNagged() {
        // The user said no (or was never asked): nothing to report, the just-in-time prompts handle it.
        val s = PermissionRevocation.update(PermissionRevocation.Snapshot(), status())
        assertThat(s.revoked).isEmpty()
        assertThat(PermissionRevocation.update(s, status()).revoked).isEmpty()
    }

    @Test fun revokedStaysUntilGrantedAgain() {
        var s = PermissionRevocation.update(PermissionRevocation.Snapshot(), status(JitFeature.LOCATION))
        s = PermissionRevocation.update(s, status())
        s = PermissionRevocation.update(s, status()) // looked again, still off
        assertThat(s.revoked).containsExactly(JitFeature.LOCATION)
        s = PermissionRevocation.update(s, status(JitFeature.LOCATION))
        assertThat(s.revoked).isEmpty()
    }

    @Test fun bluetoothAndNearbyAreOneSwitchAndNamedOnce() {
        val both = setOf(JitFeature.BLUETOOTH, JitFeature.NEARBY, JitFeature.CAMERA)
        assertThat(PermissionRevocation.toReport(both)).containsExactly(JitFeature.BLUETOOTH, JitFeature.CAMERA).inOrder()
        assertThat(PermissionRevocation.toReport(setOf(JitFeature.NEARBY))).containsExactly(JitFeature.NEARBY)
        assertThat(PermissionRevocation.toReport(setOf(JitFeature.CAMERA, JitFeature.LOCATION)))
            .containsExactly(JitFeature.LOCATION, JitFeature.CAMERA).inOrder()
    }

    // ---- real permission state (Robolectric permission shadow) ----------------------------------

    @Test fun locationTurnedOffInTheSystemSettingsIsFoundOnResume() {
        shadowOf(application).grantPermissions(*location)
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).isEmpty()

        // The user revokes it in the system settings (the process is ended by Android; the state lives in the preferences).
        shadowOf(application).denyPermissions(*location)
        PermissionWatch.reset()
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).containsExactly(JitFeature.LOCATION)

        // Granted again: the notice goes away by itself.
        shadowOf(application).grantPermissions(*location)
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).isEmpty()
    }

    @Test fun coarseOnlyStillCountsAsLocation() {
        shadowOf(application).grantPermissions(*location)
        PermissionWatch.refresh(application)
        shadowOf(application).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).isEmpty()
    }

    @Test fun dismissedNoticeStaysGoneUntilTheNextRevocation() {
        shadowOf(application).grantPermissions(Manifest.permission.CAMERA)
        PermissionWatch.refresh(application)
        shadowOf(application).denyPermissions(Manifest.permission.CAMERA)
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).containsExactly(JitFeature.CAMERA)

        PermissionWatch.dismiss(application, PermissionWatch.revoked.value)
        assertThat(PermissionWatch.revoked.value).isEmpty()
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).isEmpty()

        shadowOf(application).grantPermissions(Manifest.permission.CAMERA)
        PermissionWatch.refresh(application)
        shadowOf(application).denyPermissions(Manifest.permission.CAMERA)
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).containsExactly(JitFeature.CAMERA)
    }

    @Test fun notificationsRevokedOnAndroid13Plus() {
        shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        PermissionWatch.refresh(application)
        shadowOf(application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        PermissionWatch.refresh(application)
        assertThat(PermissionWatch.revoked.value).containsExactly(JitFeature.NOTIFICATIONS)
    }
}
