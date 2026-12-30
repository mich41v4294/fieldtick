package app.fieldtick.engine.android

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32, 34])
class BroadcastsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun delivered(source: BroadcastSource, action: String): Boolean {
        val got = mutableListOf<Intent>()
        context.registerBroadcast(IntentFilter(action), source) { got += it }.use {
            context.sendBroadcast(Intent(action))
            ShadowLooper.idleMainLooper()
        }
        return got.size == 1
    }

    @Test fun aSystemReceiverGetsAProtectedBroadcast() {
        assertThat(delivered(BroadcastSource.System, BluetoothAdapter.ACTION_STATE_CHANGED)).isTrue()
    }

    @Test fun anAppReceiverGetsTheAppsOwnBroadcast() {
        // On a device the app holds its own signature permission (androidx's emulation of RECEIVER_NOT_EXPORTED below API 33); Robolectric does not grant it.
        shadowOf(context as android.app.Application).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        assertThat(delivered(BroadcastSource.App, "app.fieldtick.test.OWN_ACTION")).isTrue()
    }

    @Test fun anExternalReceiverRegisters() {
        assertThat(delivered(BroadcastSource.External, "app.fieldtick.test.EXTERNAL_ACTION")).isTrue()
    }
}
