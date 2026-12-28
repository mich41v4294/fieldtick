package app.fieldtick.ui.pip

import android.app.AppOpsManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import android.util.Rational
import app.fieldtick.R
import app.fieldtick.service.RadiacodeService
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The Android side of picture-in-picture ([PipSupport]): the parameters handed to the system and the two capability checks. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PipSupportTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun `the window is 4 by 3`() {
        assertThat(PipSupport.params(autoEnter = true).aspectRatio).isEqualTo(Rational(4, 3))
        assertThat(PipSupport.params(autoEnter = false).aspectRatio).isEqualTo(Rational(4, 3))
    }

    @Test fun `auto-enter follows the argument`() {
        assertThat(PipSupport.params(autoEnter = true).isAutoEnterEnabled).isTrue()
        assertThat(PipSupport.params(autoEnter = false).isAutoEnterEnabled).isFalse()
    }

    @Test fun `seamless resize is off and there is no source-rect hint`() {
        for (autoEnter in listOf(true, false)) {
            val p = PipSupport.params(autoEnter)
            assertThat(p.isSeamlessResizeEnabled).isFalse()
            assertThat(p.sourceRectHint).isNull()
        }
    }

    @Test fun `without app actions the menu would show the media session's buttons, so params carry the given actions`() {
        assertThat(PipSupport.params(autoEnter = true).actions).isEmpty()
        val p = PipSupport.params(autoEnter = true, actions = listOf(PipSupport.muteAction(context, muted = false)))
        assertThat(p.actions).hasSize(1)
    }

    @Test fun `the mute button reads Mute while sounds play and Unmute while muted`() {
        val mute = PipSupport.muteAction(context, muted = false)
        assertThat(mute.title.toString()).isEqualTo(context.getString(R.string.ft_notif_mute))
        assertThat(mute.contentDescription.toString()).isEqualTo(context.getString(R.string.ft_notif_mute))
        assertThat(mute.icon.resId).isEqualTo(R.drawable.ic_pip_volume_up)
        val unmute = PipSupport.muteAction(context, muted = true)
        assertThat(unmute.title.toString()).isEqualTo(context.getString(R.string.ft_notif_unmute))
        assertThat(unmute.icon.resId).isEqualTo(R.drawable.ic_pip_volume_off)
        assertThat(unmute.isEnabled).isTrue()
    }

    @Test fun `the mute button sends the survey service the same toggle as the notification`() {
        val pi = PipSupport.muteAction(context, muted = false).actionIntent
        val shadow = shadowOf(pi)
        assertThat(shadow.isServiceIntent).isTrue()
        assertThat(shadow.isImmutable).isTrue()
        assertThat(shadow.savedIntent.action).isEqualTo(RadiacodeService.ACTION_TOGGLE_MUTE)
        assertThat(shadow.savedIntent.component?.className).isEqualTo(RadiacodeService::class.java.name)
    }

    @Test fun `device support follows the system feature`() {
        val pm = shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        assertThat(PipSupport.deviceSupports(context)).isTrue()
        pm.setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, false)
        assertThat(PipSupport.deviceSupports(context)).isFalse()
    }

    @Test fun `the system's per-app switch is read from app ops`() {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val shadow = shadowOf(ops)
        shadow.setMode(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName, AppOpsManager.MODE_ALLOWED)
        assertThat(PipSupport.systemAllows(context)).isTrue()
        shadow.setMode(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName, AppOpsManager.MODE_IGNORED)
        assertThat(PipSupport.systemAllows(context)).isFalse()
        shadow.setMode(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, Process.myUid(), context.packageName, AppOpsManager.MODE_ERRORED)
        assertThat(PipSupport.systemAllows(context)).isFalse()
    }
}
