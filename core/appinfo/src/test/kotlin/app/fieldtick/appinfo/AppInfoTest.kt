package app.fieldtick.appinfo

import android.app.Application
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 34])
class AppInfoTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `reads version name, code and package from the package manager`() {
        shadowOf(app.packageManager).installPackage(
            PackageInfo().apply {
                packageName = app.packageName
                versionName = "1.2.3"
                @Suppress("DEPRECATION")
                versionCode = 42
            },
        )
        val info = AppInfo.of(app)
        assertThat(info.packageName).isEqualTo(app.packageName)
        assertThat(info.versionName).isEqualTo("1.2.3")
        assertThat(info.versionCode).isEqualTo(42L)
        assertThat(info.userAgent).isEqualTo("FieldTick/1.2.3 (Android; personal viewer)")
    }

    @Test
    fun `user agent names the app and version only`() {
        assertThat(UserAgent.of("0.2.1")).isEqualTo("FieldTick/0.2.1 (Android; personal viewer)")
        assertThat(UserAgent.of("")).isEqualTo("FieldTick/0 (Android; personal viewer)")
        // Generic: no device model, no identifiers, no package name.
        assertThat(UserAgent.of("1.0")).doesNotContain(android.os.Build.MODEL ?: "\u0000")
        assertThat(UserAgent.of("1.0")).doesNotContain(app.packageName)
    }
}
