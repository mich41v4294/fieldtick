package app.fieldtick.ui.detectoradd

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DetectorGuideShareTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun clearFileProviderCache() {
        FileProvider::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && Map::class.java.isAssignableFrom(it.type) }
            .forEach { field ->
                field.isAccessible = true
                (field.get(null) as? MutableMap<*, *>)?.clear()
            }
    }

    @Test fun `share sheet carries a readable zip URI and read grant`() {
        val file = File(context.cacheDir, "backups/fieldtick-guide-test.zip").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0x50, 0x4b, 0x05, 0x06) + ByteArray(18))
        }
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = DetectorGuideShare.sendIntent(uri, file.name, "Detector report")

        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("application/zip")
        @Suppress("DEPRECATION")
        assertThat(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(send.getStringExtra(Intent.EXTRA_TITLE)).isEqualTo(file.name)
        assertThat(send.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("Detector report")
        assertThat(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(send.clipData!!.getItemAt(0).uri).isEqualTo(uri)
        assertThat(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }).isEqualTo(file.readBytes())

        val chooser = DetectorGuideShare.chooser(send, "Share detector report")
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        @Suppress("DEPRECATION")
        val inner = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertThat(inner.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(inner.type).isEqualTo("application/zip")
    }
}
