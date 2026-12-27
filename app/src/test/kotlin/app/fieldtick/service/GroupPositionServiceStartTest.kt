package app.fieldtick.service

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * "Share my position" (GroupPositionService) is a location foreground service: started without the location permission, its
 * startForeground() throws, it never enters the foreground and the system kills the app ("did not call startForeground").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GroupPositionServiceStartTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun withoutTheLocationPermissionNothingIsStarted() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        assertThat(GroupPositionService.start(app)).isFalse()
        assertThat(shadowOf(app).nextStartedService).isNull()
    }

    @Test fun withTheLocationPermissionTheServiceIsStarted() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertThat(GroupPositionService.start(app)).isTrue()
        assertThat(shadowOf(app).nextStartedService?.component?.className).isEqualTo(GroupPositionService::class.java.name)
    }
}
