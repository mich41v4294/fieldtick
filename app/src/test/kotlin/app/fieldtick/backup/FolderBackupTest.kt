package app.fieldtick.backup

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import app.fieldtick.data.backup.BackupArchive
import app.fieldtick.data.backup.BackupManifest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Automatic backup into a folder: retention, provider refusals, lost permission, worker bookkeeping. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FolderBackupTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tree = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AFieldTick")
    private val manifest = BackupManifest(1, 0, 2, 1, 1, 0, 0, 0)
    private val now = 1_798_034_400_000L // 2026-12-23 14:00 UTC

    @After fun tearDown() = scope.cancel()

    /** In-memory SAF folder. */
    private class FakeFolder(names: List<String>) : BackupFolder {
        val files = linkedMapOf<String, ByteArrayOutputStream>().apply { names.forEach { put(it, ByteArrayOutputStream()) } }
        var refuseCreate: Exception? = null
        var failWrite = false
        override fun list() = files.keys.map { BackupFolder.Entry(it, it) }
        override fun create(name: String, mime: String): BackupFolder.Entry {
            refuseCreate?.let { throw it }
            files[name] = ByteArrayOutputStream()
            return BackupFolder.Entry(name, name)
        }
        override fun openOutput(entry: BackupFolder.Entry): OutputStream {
            if (failWrite) throw IOException("disk full")
            return files.getValue(entry.id)
        }
        override fun delete(entry: BackupFolder.Entry) { files.remove(entry.id) }
    }

    private fun backups(prefs: BackupPrefsStore?) = LocalBackups(
        resolver = context.contentResolver,
        backupsDir = { File(context.cacheDir, "backups") },
        createArchive = { f -> f.parentFile?.mkdirs(); f.writeBytes(ByteArray(4096) { 1 }); BackupArchive(f, manifest) },
        stageRestore = { manifest },
        prefs = prefs,
        appVersion = "0.1.0",
        nowWallMs = { now },
    )

    private fun prefs() = BackupPrefsStore.create(context, scope, "folder_test_${System.nanoTime()}")

    @Test fun writesANewBackupAndKeepsOnlyTheNewestOnes() = runTest {
        val folder = FakeFolder(
            listOf(
                "FieldTick-backup-2026-12-19_030000-v0.1.0.zip",
                "FieldTick-backup-2026-12-20_030000-v0.1.0.zip",
                "FieldTick-backup-2026-12-21_030000-v0.1.0.zip",
                "FieldTick-backup-2026-12-22_1730-v0.1.0.zip",
                "rock-photos.zip",
                "notes.txt",
            ),
        )
        val r = backups(null).runFolderBackup(folder, keep = 3)

        assertThat(r).isInstanceOf(FolderRunResult.Done::class.java)
        val done = r as FolderRunResult.Done
        assertThat(done.sizeBytes).isEqualTo(4096)
        assertThat(folder.files.getValue(done.name).size()).isEqualTo(4096)
        assertThat(folder.files.keys).containsExactly(
            "FieldTick-backup-2026-12-21_030000-v0.1.0.zip",
            "FieldTick-backup-2026-12-22_1730-v0.1.0.zip",
            done.name,
            "rock-photos.zip",
            "notes.txt",
        )
        assertThat(done.deleted).containsExactly("FieldTick-backup-2026-12-19_030000-v0.1.0.zip", "FieldTick-backup-2026-12-20_030000-v0.1.0.zip")
    }

    @Test fun providerRefusalsNeedTheUserAndHalfWrittenFilesAreRemoved() = runTest {
        val refusing = FakeFolder(emptyList()).apply { refuseCreate = UnsupportedOperationException("Create not supported") }
        assertThat(backups(null).runFolderBackup(refusing, 10)).isEqualTo(FolderRunResult.NeedsUser(FolderProblem.UNSUPPORTED, "Create not supported"))

        val revoked = FakeFolder(emptyList()).apply { refuseCreate = SecurityException("Permission Denial") }
        assertThat((backups(null).runFolderBackup(revoked, 10) as FolderRunResult.NeedsUser).problem).isEqualTo(FolderProblem.ACCESS_LOST)

        val full = FakeFolder(listOf("FieldTick-backup-2026-12-01_0300.zip")).apply { failWrite = true }
        assertThat(backups(null).runFolderBackup(full, 1)).isEqualTo(FolderRunResult.Failed("disk full"))
        // The created-but-unwritten file is deleted; the older backup is not touched by a failed run.
        assertThat(full.files.keys).containsExactly("FieldTick-backup-2026-12-01_0300.zip")
    }

    @Test fun workerRecordsSuccessAndProblems() = runTest {
        val prefs = prefs()
        prefs.update { it.copy(folder = FolderBackupConfig(treeUri = tree.toString(), folderName = "FieldTick", keep = 2), folderProblem = FolderProblem.FAILED) }
        val folder = FakeFolder(listOf("FieldTick-backup-2026-12-01_0300.zip", "FieldTick-backup-2026-12-02_0300.zip"))

        val ok = FolderBackupWorker.run(context, prefs, backups(prefs), attempt = 0, nowWallMs = { now }, hasPermission = { it == tree }) { folder }
        assertThat(ok).isEqualTo(ListenableWorker.Result.success())
        val p = prefs.current()
        assertThat(p.last).isEqualTo(BackupRecord(now, 4096, BackupKind.FOLDER, "FieldTick"))
        assertThat(p.folderLastRunWallMs).isEqualTo(now)
        assertThat(p.folderProblem).isNull()
        assertThat(folder.files).hasSize(2)

        // Permission revoked (e.g. app data of the provider cleared): no retry, the UI asks to pick again.
        val lost = FolderBackupWorker.run(context, prefs, backups(prefs), attempt = 0, hasPermission = { false }) { folder }
        assertThat(lost).isEqualTo(ListenableWorker.Result.failure())
        assertThat(prefs.current().folderProblem).isEqualTo(FolderProblem.ACCESS_LOST)

        // Transient I/O errors are retried, then reported.
        folder.failWrite = true
        assertThat(FolderBackupWorker.run(context, prefs, backups(prefs), attempt = 0, hasPermission = { true }) { folder })
            .isEqualTo(ListenableWorker.Result.retry())
        assertThat(FolderBackupWorker.run(context, prefs, backups(prefs), attempt = FolderBackupWorker.MAX_ATTEMPTS - 1, hasPermission = { true }) { folder })
            .isEqualTo(ListenableWorker.Result.failure())
        assertThat(prefs.current().folderProblem).isEqualTo(FolderProblem.FAILED)
        assertThat(prefs.current().folderError).isEqualTo("disk full")
    }

    @Test fun workerDoesNothingWhenTurnedOff() = runTest {
        val prefs = prefs()
        val folder = FakeFolder(emptyList())
        assertThat(FolderBackupWorker.run(context, prefs, backups(prefs), attempt = 0, hasPermission = { true }) { folder })
            .isEqualTo(ListenableWorker.Result.success())
        assertThat(folder.files).isEmpty()
    }

    @Test fun prefsRoundTrip() = runTest {
        val prefs = prefs()
        assertThat(prefs.ensureFirstSeen(now)).isEqualTo(now)
        assertThat(prefs.ensureFirstSeen(now + 1000)).isEqualTo(now)
        prefs.recordBackup(BackupRecord(now, 10, BackupKind.SHARE, "Drive"))
        prefs.recordBackup(BackupRecord(now - 5, 20, BackupKind.FILE, null)) // older: ignored
        prefs.update { it.copy(reminderDays = 14, folder = FolderBackupConfig(treeUri = tree.toString(), afterSession = true, chargingOnly = true, keep = 30)) }
        val p = prefs.current()
        assertThat(p.last).isEqualTo(BackupRecord(now, 10, BackupKind.SHARE, "Drive"))
        assertThat(p.reminderDays).isEqualTo(14)
        assertThat(p.folder).isEqualTo(FolderBackupConfig(treeUri = tree.toString(), afterSession = true, chargingOnly = true, keep = 30))
    }
}
