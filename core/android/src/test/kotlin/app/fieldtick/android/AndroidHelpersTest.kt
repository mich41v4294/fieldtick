package app.fieldtick.android

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.IntentFilter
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

    @Test fun aRegisteredReceiverGetsBroadcastsUntilClosed() {
        val seen = mutableListOf<String?>()
        val registration = app.registerBroadcast(IntentFilter("test.PING")) { seen += it.getStringExtra("n") }
        app.sendBroadcast(Intent("test.PING").putExtra("n", "1"))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        registration.close()
        registration.close() // safe twice
        app.sendBroadcast(Intent("test.PING").putExtra("n", "2"))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertThat(seen).containsExactly("1")
    }

    @Test fun androidClockReadsTheDeviceClocks() {
        val a = AndroidClock.elapsedMs()
        assertThat(AndroidClock.elapsedMs()).isAtLeast(a)
        assertThat(AndroidClock.nowMs()).isGreaterThan(1_700_000_000_000L)
    }
}
