package app.fieldtick.android

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidHelpersTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun isGrantedFollowsTheGrantedPermissions() {
        assertThat(app.isGranted(Manifest.permission.CAMERA)).isFalse()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertThat(app.isGranted(Manifest.permission.CAMERA)).isTrue()
        assertThat(app.isGranted(Manifest.permission.RECORD_AUDIO)).isFalse()
    }

    @Test fun androidClockReadsTheDeviceClocks() {
        val a = AndroidClock.elapsedMs()
        assertThat(AndroidClock.elapsedMs()).isAtLeast(a)
        assertThat(AndroidClock.nowMs()).isGreaterThan(1_700_000_000_000L)
    }
}
