package app.fieldtick.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.backup.BackupArchive
import app.fieldtick.data.backup.BackupManifest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Save to a SAF document, restore from one, share preparation; with a fake documents provider. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LocalBackupsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: BackupPrefsStore
    private lateinit var dir: File
    private val manifest = BackupManifest(format = 1, createdAt = 42, dbVersion = 2, sessions = 3, finds = 4, rockMeasurements = 0, spectra = 0, photos = 1)
    private val staged = mutableListOf<ByteArray>()

    @Before fun setUp() {
        FakeDocs.reset()
        Robolectric.setupContentProvider(FakeDocs::class.java, FakeDocs.AUTHORITY)
        prefs = BackupPrefsStore.create(context, scope, "backup_test_${System.nanoTime()}")
        dir = File(context.cacheDir, "backups")
    }

    @After fun tearDown() = scope.cancel()

    /** A small, valid ZIP standing in for BackupSource.createBackup (real archives are tested in :core:data). */
    private fun fakeArchive(sizeKb: Int = 300): suspend (File) -> BackupArchive = { f ->
        f.parentFile?.mkdirs()
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json")); z.write("{}".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("database/fieldtick.db")); z.write(ByteArray(sizeKb * 1024) { (it % 251).toByte() }); z.closeEntry()
        }
        BackupArchive(f, manifest)
    }

    private fun backups(
        archive: suspend (File) -> BackupArchive = fakeArchive(),
        now: Long = 1_798_034_400_000L,
    ) = LocalBackups(
        resolver = context.contentResolver,
        backupsDir = { dir },
        createArchive = archive,
        stageRestore = { f -> staged += f.readBytes(); manifest },
        prefs = prefs,
        appVersion = "0.1.0",
        nowWallMs = { now },
    )

    @Test fun saveStreamsTheZipIntoTheChosenDocumentAndRecordsIt() = runTest {
        val uri = FakeDocs.doc("FieldTick-backup.zip")
        val sink = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(uri, sink)
        val progress = mutableListOf<Float?>()

        val m = backups().saveTo(uri, "FieldTick-backup.zip") { progress += it }

        assertThat(m).isEqualTo(manifest)
        val names = ZipInputStream(ByteArrayInputStream(sink.toByteArray())).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertThat(names).containsExactly("manifest.json", "database/fieldtick.db").inOrder()
        assertThat(progress.first()).isNull() // building
        assertThat(progress.last()).isEqualTo(1f)
        val last = prefs.current().last!!
        assertThat(last.kind).isEqualTo(BackupKind.FILE)
        assertThat(last.label).isEqualTo("FieldTick-backup.zip")
        assertThat(last.sizeBytes).isEqualTo(sink.size().toLong())
        assertThat(dir.listFiles().orEmpty().filter { it.name.endsWith(".zip") }).isEmpty() // temp file removed
    }

    @Test fun failedSaveDeletesTheHalfWrittenDocument() = runTest {
        val uri = FakeDocs.doc("broken.zip")
        shadowOf(context.contentResolver).registerOutputStream(uri, object : OutputStream() {
            var n = 0
            override fun write(b: Int) { if (++n > 1000) throw IOException("No space left") }
            override fun write(b: ByteArray, off: Int, len: Int) { n += len; if (n > 1_000) throw IOException("No space left") }
        })
        val error = runCatching { backups().saveTo(uri, null) }.exceptionOrNull()
        assertThat(error).hasMessageThat().contains("No space left")
        assertThat(FakeDocs.deleted).containsExactly(uri)
        assertThat(prefs.current().last).isNull()
    }

    @Test fun cancelledSaveDeletesTheDocument() = runTest {
        val uri = FakeDocs.doc("cancelled.zip")
        shadowOf(context.contentResolver).registerOutputStream(uri, ByteArrayOutputStream())
        val building = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slowArchive: suspend (File) -> BackupArchive = { f -> building.complete(Unit); release.await(); fakeArchive()(f) }
        val job = async(Dispatchers.IO) { backups(archive = slowArchive).saveTo(uri, null) }
        building.await()
        job.cancel()
        job.join()
        assertThat(job.isCancelled).isTrue()
        assertThat(FakeDocs.deleted).containsExactly(uri)
    }

    @Test fun restoreCopiesTheDocumentToTheCacheAndStagesIt() = runTest {
        val bytes = ByteArray(150_000) { (it % 7).toByte() }
        val uri = FakeDocs.doc("from-drive.zip")
        FakeDocs.sizes[uri] = bytes.size.toLong()
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        val progress = mutableListOf<Float?>()

        val m = backups().restoreFrom(uri) { progress += it }

        assertThat(m).isEqualTo(manifest)
        assertThat(staged.single()).isEqualTo(bytes)
        assertThat(progress.filterNotNull().last()).isEqualTo(1f)
        assertThat(dir.listFiles().orEmpty().filter { it.name.startsWith(".restore") }).isEmpty()
    }

    @Test fun cancellingDuringStagingDiscardsTheStagedRestore() = runTest {
        val uri = FakeDocs.doc("cancel-restore.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(ByteArray(1000)))
        val staging = CompletableDeferred<Unit>()
        val latch = java.util.concurrent.CountDownLatch(1)
        var discarded = 0
        val b = LocalBackups(
            resolver = context.contentResolver,
            backupsDir = { dir },
            createArchive = fakeArchive(),
            // Like BackupSource: blocking work that finishes even if the coroutine is cancelled meanwhile.
            stageRestore = { f -> staging.complete(Unit); latch.await(); staged += f.readBytes(); manifest },
            discardPendingRestore = { discarded++ },
            prefs = prefs,
            appVersion = "0.1.0",
        )
        val job = async(Dispatchers.IO) { b.restoreFrom(uri) }
        staging.await()
        job.cancel()
        latch.countDown()
        job.join()
        assertThat(job.isCancelled).isTrue()
        assertThat(discarded).isEqualTo(1)
    }

    @Test fun shareCopyLivesInTheFileProviderBackupsDirWithAFriendlyName() = runTest {
        val first = backups().prepareShare()
        val second = backups().prepareShare()
        assertThat(first.file.parentFile).isEqualTo(dir)
        assertThat(first.file.name).startsWith("FieldTick-backup-2026-12-23_")
        assertThat(first.file.name).contains("-v0.1.0-")
        assertThat(first.file.name).endsWith(".zip")
        assertThat(second.file).isNotEqualTo(first.file)
        assertThat(first.file.exists()).isTrue()
        assertThat(second.file.exists()).isTrue()
        assertThat(first.sizeBytes).isEqualTo(first.file.length())
        assertThat(first.manifest).isEqualTo(manifest)
    }

    /** Minimal documents provider: answers size queries and records `deleteDocument` calls. */
    class FakeDocs : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val c = MatrixCursor(arrayOf(OpenableColumns.SIZE))
            c.addRow(arrayOf<Any?>(sizes[uri]))
            return c
        }
        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method == METHOD_DELETE) {
                @Suppress("DEPRECATION")
                extras?.getParcelable<Uri>(EXTRA_URI)?.let { deleted += it }
            }
            return Bundle()
        }
        override fun getType(uri: Uri): String = "application/zip"
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

        companion object {
            const val AUTHORITY = "app.fieldtick.test.documents"
            // DocumentsContract.METHOD_DELETE_DOCUMENT / EXTRA_URI (hidden constants).
            const val METHOD_DELETE = "android:deleteDocument"
            const val EXTRA_URI = "uri"
            val deleted = mutableListOf<Uri>()
            val sizes = mutableMapOf<Uri, Long>()
            fun doc(name: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, name)
            fun reset() { deleted.clear(); sizes.clear() }
        }
    }
}
