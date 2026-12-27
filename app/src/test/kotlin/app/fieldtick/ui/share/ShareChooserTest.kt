package app.fieldtick.ui.share

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.MainActivity
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShareChooserTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun ourOwnImportActivityIsNotOfferedAsShareTarget() {
        val send = Intent(Intent.ACTION_SEND).setType("image/png")
        val chooser = ShareChooser.create(context, send, "Share")
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        @Suppress("DEPRECATION")
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.map { it as ComponentName }
        assertThat(excluded).contains(ComponentName(context, MainActivity::class.java))
        assertThat(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
    }
}
