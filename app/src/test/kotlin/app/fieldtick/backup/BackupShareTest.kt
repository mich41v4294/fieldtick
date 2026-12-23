package app.fieldtick.backup

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The share-sheet route: FileProvider URI, ACTION_SEND extras and grants, chooser callback, Drive resolves it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackupShareTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /**
     * FileProvider caches its path roots statically per authority; in a Robolectric JVM that cache still points
     * at an earlier test's temporary data dir. Clear it so roots come from this test's context.
     */
    @Before fun clearFileProviderCache() {
        FileProvider::class.java.declaredFields
            .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && Map::class.java.isAssignableFrom(it.type) }
            .forEach { f -> f.isAccessible = true; (f.get(null) as? MutableMap<*, *>)?.clear() }
    }

    private fun backupFile(): File = File(context.cacheDir, "backups/FieldTick-backup-2026-12-23_1405-v0.1.0.zip").apply {
        parentFile?.mkdirs()
        writeBytes(byteArrayOf(0x50, 0x4b, 0x05, 0x06) + ByteArray(18))
    }

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)

    @Test fun backupZipIsServedByTheAppFileProvider() {
        val file = backupFile()
        val uri = uriOf(file)
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(uri.authority).isEqualTo(context.packageName + ".fileprovider")
        assertThat(uri.lastPathSegment).isEqualTo(file.name)
        assertThat(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }).isEqualTo(file.readBytes())
    }

    @Test fun sendIntentCarriesTheZipWithAReadGrant() {
        val file = backupFile()
        val uri = uriOf(file)
        val send = BackupShare.sendIntent(uri, file.name, "FieldTick backup")

        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("application/zip")
        @Suppress("DEPRECATION")
        assertThat(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)).isEqualTo(uri)
        assertThat(send.getStringExtra(Intent.EXTRA_TITLE)).isEqualTo(file.name)
        assertThat(send.getStringExtra(Intent.EXTRA_SUBJECT)).isEqualTo("FieldTick backup")
        assertThat(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        assertThat(send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION).isEqualTo(0)
        // ClipData makes the grant reach the target through the chooser.
        assertThat(send.clipData!!.getItemAt(0).uri).isEqualTo(uri)
    }

    @Test fun chooserWrapsTheSendAndReportsTheChosenAppToOurReceiver() {
        val file = backupFile()
        val send = BackupShare.sendIntent(uriOf(file), file.name, null)
        val chooser = BackupShare.chooser(context, send, "Back up FieldTick to…", sizeBytes = 22, createdWallMs = 42)

        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        assertThat(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isNotEqualTo(0)
        @Suppress("DEPRECATION")
        val inner = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertThat(inner.action).isEqualTo(Intent.ACTION_SEND)
        // (Robolectric's PendingIntent has no IntentSender, so EXTRA_CHOSEN_COMPONENT_INTENT_SENDER can't be checked here.)
        // The callback PendingIntent we registered: explicit, to our non-exported receiver.
        val pending = android.app.PendingIntent.getBroadcast(
            context, BackupShare.REQUEST_CODE,
            Intent(context, BackupShareReceiver::class.java).setPackage(context.packageName),
            android.app.PendingIntent.FLAG_NO_CREATE or android.app.PendingIntent.FLAG_MUTABLE,
        )
        assertThat(pending).isNotNull()
        val callback = shadowOf(pending).savedIntent
        assertThat(callback.component).isEqualTo(ComponentName(context, BackupShareReceiver::class.java))
        assertThat(callback.getLongExtra(BackupShare.EXTRA_SIZE, -1)).isEqualTo(22)
    }

    @Test fun googleDriveResolvesTheSendIntent() {
        val pm = context.packageManager
        val drive = ComponentName("com.google.android.apps.docs", "com.google.android.apps.docs.drive.UploadMenuActivity")
        shadowOf(pm).installPackage(
            PackageInfo().apply {
                packageName = drive.packageName
                applicationInfo = ApplicationInfo().apply { packageName = drive.packageName; nonLocalizedLabel = "Drive" }
            },
        )
        shadowOf(pm).addActivityIfNotPresent(drive)
        shadowOf(pm).addIntentFilterForActivity(drive, IntentFilter(Intent.ACTION_SEND).apply { addDataType("*/*"); addCategory(Intent.CATEGORY_DEFAULT) })

        val send = BackupShare.sendIntent(uriOf(backupFile()), "x.zip", null)
        val targets = pm.queryIntentActivities(send, 0).map { it.activityInfo.packageName }
        assertThat(targets).contains("com.google.android.apps.docs")
        assertThat(BackupShare.appLabel(pm, drive)).isEqualTo("Drive")
    }
}
