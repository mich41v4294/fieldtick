package app.fieldtick.importer

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Another app's share / open-with intent must not make FieldTick read its own storage with its own rights
 * (database, no_backup keys, preferences, FileProvider files) or a device file.
 */
@RunWith(RobolectricTestRunner::class)
class IntentUriExtractorSecurityTest {
    private val pkg = "app.fieldtick"

    private fun view(uri: String) = Intent(Intent.ACTION_VIEW).apply { setDataAndType(Uri.parse(uri), "application/octet-stream") }

    @Test fun `file URIs into the app's private storage or devices are dropped`() {
        for (u in listOf(
            "file:///data/user/0/app.fieldtick/databases/fieldtick.db",
            "file:///data/data/app.fieldtick/no_backup/integrations/mqtt_credentials.bin",
            "file:///storage/emulated/0/../../../data/data/app.fieldtick/shared_prefs/x.xml",
            "file:///sdcard/../data/user/0/app.fieldtick/files/photos/a.jpg",
            "file:///storage/emulated/0/Android/data/app.fieldtick/files/captures/c.bin",
            "file:///dev/zero",
            "file:///proc/self/maps",
        )) {
            assertThat(IntentUriExtractor.extract(view(u), ownPackage = pkg)).isEmpty()
        }
    }

    @Test fun `our own FileProvider is dropped, any letter case`() {
        assertThat(IntentUriExtractor.extract(view("content://app.fieldtick.fileprovider/backups/b.zip"), ownPackage = pkg)).isEmpty()
        assertThat(IntentUriExtractor.extract(view("content://APP.FIELDTICK.FileProvider/photos/p.jpg"), ownPackage = pkg)).isEmpty()
        // Multi-user form: the resolver strips "<userId>@" and still reaches our provider.
        assertThat(IntentUriExtractor.extract(view("content://0@app.fieldtick.fileprovider/backups/b.zip"), ownPackage = pkg)).isEmpty()
        assertThat(IntentUriExtractor.extract(view("content://10@APP.FIELDTICK.fileprovider/x"), ownPackage = pkg)).isEmpty()
        val own = Uri.parse("content://app.fieldtick.fileprovider/exports/e.gpx")
        val other = Uri.parse("content://com.example.files/doc/7")
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(own, other))
            clipData = ClipData.newRawUri("own", own)
        }
        assertThat(IntentUriExtractor.extract(send, ownPackage = pkg).map { it.uri }).containsExactly(other)
    }

    @Test fun `shared files from other apps still arrive`() {
        for (u in listOf(
            "content://com.android.providers.downloads.documents/document/42",
            "content://com.example.fieldtick.fileprovider/x.gpx",
            "file:///storage/emulated/0/Download/walk.gpx",
            "file:///sdcard/Download/walk.gpx",
        )) {
            assertThat(IntentUriExtractor.extract(view(u), ownPackage = pkg).map { it.uri.toString() }).containsExactly(u)
        }
    }

    @Test fun `without a package (in-app callers) nothing is filtered`() {
        val u = "file:///data/user/0/app.fieldtick/cache/x.gpx"
        assertThat(IntentUriExtractor.extract(view(u)).map { it.uri.toString() }).containsExactly(u)
    }
}
