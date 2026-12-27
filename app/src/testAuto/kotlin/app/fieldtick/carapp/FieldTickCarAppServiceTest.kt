package app.fieldtick.carapp

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import androidx.car.app.HostInfo
import androidx.car.app.validation.HostValidator
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The car app service is exported: release builds must accept Google's car hosts only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FieldTickCarAppServiceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun `release allowlist is exactly Android Auto and the Automotive template host`() {
        val allowed = FieldTickCarAppService.hostValidator(context, debuggable = false).allowedHosts
        assertThat(allowed.keys).containsExactly(
            "com.google.android.projection.gearhead",
            "com.google.android.apps.automotive.templates.host",
        )
        // Signing-certificate digests (SHA-256 hex), not package names alone.
        allowed.values.flatten().forEach { assertThat(it).matches("[0-9a-f]{64}") }
    }

    @Test fun `release validator rejects unknown hosts`() {
        val v = FieldTickCarAppService.hostValidator(context, debuggable = false)
        assertThat(v).isNotSameInstanceAs(HostValidator.ALLOW_ALL_HOSTS_VALIDATOR)
        // Not installed at all.
        assertThat(v.isValidHost(HostInfo("com.example.not.installed", 12_345))).isFalse()
        // Installed and signed, but not on the allowlist.
        val pkg = "com.example.fake.carhost"
        shadowOf(context.packageManager).installPackage(
            PackageInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { packageName = pkg; uid = 23_456 }
                @Suppress("DEPRECATION")
                signatures = arrayOf(Signature("0102030405060708"))
            },
        )
        assertThat(v.isValidHost(HostInfo(pkg, 23_456))).isFalse()
    }

    @Test fun `debuggable builds allow every host (Desktop Head Unit)`() {
        assertThat(FieldTickCarAppService.hostValidator(context, debuggable = true)).isSameInstanceAs(HostValidator.ALLOW_ALL_HOSTS_VALIDATOR)
    }
}
