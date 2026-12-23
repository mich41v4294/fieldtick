package app.fieldtick.drive

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.backup.BackupState
import app.fieldtick.drive.api.DriveApi
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DriveBackupManagerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val drive = FakeDrive()
    private val auth = FakeAuth()
    private val archives = FakeArchives()
    private val scheduler = FakeScheduler()
    private lateinit var prefs: DrivePrefs
    private var now = 1_766_500_000_000L

    @Before fun setUp() {
        drive.start()
        prefs = DrivePrefs(ctx.getSharedPreferences("drive-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
        archives.createdAt = now
    }

    @After fun tearDown() = drive.stop()

    private fun manager(
        config: DriveClientConfig.ParseResult = DriveClientConfig.parse("123-abc.apps.googleusercontent.com"),
        chunk: Long = DriveApi.CHUNK_GRANULARITY,
        install: String = "install-a",
    ) = DriveBackupManager(
        configResult = config,
        auth = auth,
        api = DriveApi(OkHttpClient(), auth, baseUrl = drive.baseUrl, chunkSize = chunk, maxAttempts = 3, sleeper = {}),
        archives = archives,
        prefs = prefs,
        scheduler = scheduler,
        workDir = tmp.newFolder("work"),
        appProperties = { mapOf(DriveBackupManager.PROP_DEVICE to "Example Phone", DriveBackupManager.PROP_APP_VERSION to "0.1.0") },
        installId = { install },
        clock = { now },
        scope = CoroutineScope(Dispatchers.Unconfined),
    )


    @Test fun backupNow_createsFolderUploadsAndRecords() = runBlocking<Unit> {
        val m = manager()
        val seen = mutableListOf<DriveBackupState>()
        val job = CoroutineScope(Dispatchers.Unconfined).launch { m.driveState.collect { seen += it } }
        val result = m.backupNow()
        job.cancel()

        val remote = result.getOrThrow()
        assertThat(drive.folders().map { it.name }).containsExactly("FieldTick Backups")
        val folder = drive.folders().single()
        val uploaded = drive.backupsIn(folder.id).single()
        assertThat(remote.id).isEqualTo(uploaded.id)
        assertThat(uploaded.bytes).isEqualTo(archives.createdBytes.single())
        assertThat(uploaded.appProperties).containsAtLeast(
            "fieldtick", "1", "deviceModel", "Example Phone", "appVersion", "0.1.0", "schema", "3", "sessions", "12", "finds", "4",
        )
        assertThat(archives.created.single().exists()).isFalse() // local zip cleaned up
        assertThat(m.driveState.value).isEqualTo(DriveBackupState.Idle(now, 700_000, "prospector@example.com"))
        assertThat(m.state.value).isEqualTo(BackupState.LastSuccess(now, 700_000))
        // Progress went through preparing → uploading (several steps) → cleaning up → idle.
        val uploads = seen.filterIsInstance<DriveBackupState.Running>().filter { it.phase == DriveBackupState.Phase.UPLOADING }
        assertThat(uploads.size).isAtLeast(3)
        assertThat(uploads.last().progress).isEqualTo(1f)
        assertThat(seen.filterIsInstance<DriveBackupState.Running>().first().phase).isEqualTo(DriveBackupState.Phase.PREPARING)
    }

    @Test fun backup_reusesCachedFolder() = runBlocking<Unit> {
        val m = manager()
        m.backupNow().getOrThrow()
        m.backupNow().getOrThrow()
        assertThat(drive.folders()).hasSize(1)
        assertThat(drive.requests.count { it == "POST /drive/v3/files" }).isEqualTo(1)
        assertThat(drive.backupsIn(drive.folders().single().id)).hasSize(2)
    }

    @Test fun backup_recreatesDeletedFolder() = runBlocking<Unit> {
        val m = manager()
        m.backupNow().getOrThrow()
        drive.folders().single().trashed = true
        m.backupNow().getOrThrow()
        assertThat(drive.folders()).hasSize(1)
        assertThat(drive.backupsIn(drive.folders().single().id)).hasSize(1)
    }

    @Test fun backup_prunesOldBackupsButKeepsForeignFiles() = runBlocking<Unit> {
        val m = manager()
        m.updateSchedule(DriveSchedule(keepCount = 3))
        val ids = mutableListOf(m.backupNow().getOrThrow().id)
        val folder = drive.folders().single().id
        val foreign = drive.put("notes.txt", folder) // no FieldTick marker
        repeat(4) { ids += m.backupNow().getOrThrow().id }
        val left = drive.backupsIn(folder)
        // Exactly the newest three FieldTick backups survive; the foreign file is untouched.
        assertThat(left.filter { it.appProperties["fieldtick"] == "1" }.map { it.id }).containsExactlyElementsIn(ids.takeLast(3))
        assertThat(left.map { it.id }).contains(foreign.id)
    }

    @Test fun backup_checksumMismatchFailsAndRemovesUpload() = runBlocking<Unit> {
        val m = manager()
        drive.corruptMd5 = true
        val r = m.backupNow()
        assertThat(r.isFailure).isTrue()
        val e = r.exceptionOrNull() as DriveBackupException
        assertThat(e.retryable).isTrue()
        assertThat(drive.backupsIn(drive.folders().single().id)).isEmpty()
        assertThat(m.driveState.value).isInstanceOf(DriveBackupState.Error::class.java)
        assertThat(m.state.value).isInstanceOf(BackupState.Failed::class.java)
    }

    @Test fun backup_revokedGrantSignsOut() = runBlocking<Unit> {
        val m = manager()
        auth.revoked = true
        val r = m.backupNow()
        assertThat((r.exceptionOrNull() as DriveBackupException).retryable).isFalse()
        val s = m.driveState.value
        assertThat(s).isInstanceOf(DriveBackupState.SignedOut::class.java)
        assertThat((s as DriveBackupState.SignedOut).reason).contains("revoked")
        assertThat(m.isAvailable).isTrue() // configured: the UI can offer "Connect"
        assertThat(m.isSignedIn).isFalse()
        assertThat((m.state.value as BackupState.Failed).message).contains("revoked")
    }

    @Test fun notConfigured() = runBlocking<Unit> {
        val m = manager(config = DriveClientConfig.parse(""))
        assertThat(m.driveState.value).isInstanceOf(DriveBackupState.NotConfigured::class.java)
        assertThat(m.isAvailable).isFalse()
        assertThat(m.backupNow().isFailure).isTrue()
        assertThat(m.listBackups().isFailure).isTrue()
        assertThrows(IllegalStateException::class.java) { m.createSignInIntent() }
        assertThat(drive.requests).isEmpty()
    }

    @Test fun signedOut_operationsFailWithoutNetwork() = runBlocking<Unit> {
        auth.signedIn = false
        val m = manager()
        assertThat(m.driveState.value).isEqualTo(DriveBackupState.SignedOut(null))
        assertThat(m.isAvailable).isTrue()
        assertThat(m.state.value).isEqualTo(BackupState.Failed(DriveBackupManager.NOT_CONNECTED))
        assertThat(m.backupNow().exceptionOrNull()!!.message).contains("Not connected")
        m.scheduleBackupNow()
        m.onSessionEnded()
        assertThat(scheduler.calls).isEmpty()
        assertThat(drive.requests).isEmpty()
    }

    @Test fun signIn_successSchedulesAndBecomesIdle() = runBlocking<Unit> {
        auth.signedIn = false
        val m = manager()
        assertThat(m.createSignInIntent().action).isEqualTo("fake.SIGN_IN")
        assertThat(m.handleSignInResult(Intent()).isSuccess).isTrue()
        assertThat(m.driveState.value).isEqualTo(DriveBackupState.Idle(null, null, "prospector@example.com"))
        assertThat(m.state.value).isEqualTo(BackupState.Idle)
        assertThat(scheduler.calls).containsExactly("periodic:true")
    }

    @Test fun signIn_cancelledStaysSignedOut() = runBlocking<Unit> {
        auth.signedIn = false
        val m = manager()
        val r = m.handleSignInResult(null)
        assertThat(r.isFailure).isTrue()
        assertThat((m.driveState.value as DriveBackupState.SignedOut).reason).contains("cancelled")
    }

    @Test fun disconnect_cancelsWorkAndSignsOut() = runBlocking<Unit> {
        val m = manager()
        m.backupNow().getOrThrow()
        m.disconnect()
        assertThat(auth.signOuts).isEqualTo(1)
        assertThat(scheduler.calls).contains("cancelAll")
        assertThat(m.driveState.value).isEqualTo(DriveBackupState.SignedOut(null))
        assertThat(prefs.lastBackupAt).isNull()
        assertThat(prefs.folderId).isNull()
    }

    @Test fun listDetailed_parsesMetadataNewestFirst() = runBlocking<Unit> {
        val m = manager()
        assertThat(m.listDetailed().getOrThrow()).isEmpty() // no folder yet: no request creates one
        assertThat(drive.folders()).isEmpty()
        val older = m.backupNow().getOrThrow()
        now += 1000
        val newer = m.backupNow().getOrThrow()
        drive.put("foreign.zip", drive.folders().single().id)
        val list = m.listDetailed().getOrThrow()
        assertThat(list.map { it.id }).containsExactly(newer.id, older.id).inOrder()
        val first = list.first()
        assertThat(first.deviceModel).isEqualTo("Example Phone")
        assertThat(first.appVersion).isEqualTo("0.1.0")
        assertThat(first.schema).isEqualTo(3)
        assertThat(first.sessions).isEqualTo(12)
        assertThat(first.finds).isEqualTo(4)
        assertThat(first.sizeBytes).isEqualTo(700_000)
        assertThat(first.md5).hasLength(32)
        assertThat(m.listBackups().getOrThrow().map { it.id }).isEqualTo(list.map { it.id })
    }

    @Test fun restore_downloadsVerifiesAndStages() = runBlocking<Unit> {
        val m = manager()
        val folder = drive.put("FieldTick Backups", "root", mime = FakeDrive.FOLDER).id
        val payload = ByteArray(300_000) { (it % 251).toByte() }
        val backup = drive.put("fieldtick-backup-x.zip", folder, mapOf("fieldtick" to "1"), payload)
        val manifest = m.restore(backup.id).getOrThrow()
        assertThat(manifest).isEqualTo(archives.manifest)
        assertThat(archives.staged).isEqualTo(payload)
        assertThat(m.driveState.value).isInstanceOf(DriveBackupState.Idle::class.java)
        assertThat(tmp.root.resolve("work").listFiles()!!.toList()).isEmpty() // temp download removed
    }

    @Test fun restore_checksumMismatchDoesNotStage() = runBlocking<Unit> {
        val m = manager()
        val folder = drive.put("FieldTick Backups", "root", mime = FakeDrive.FOLDER).id
        val backup = drive.put("b.zip", folder, mapOf("fieldtick" to "1"), ByteArray(1000) { 1 })
        drive.corruptMd5 = true
        assertThat(m.restore(backup.id).isFailure).isTrue()
        assertThat(archives.staged).isNull()
        assertThat(m.driveState.value).isInstanceOf(DriveBackupState.Error::class.java)
    }

    @Test fun delete_removesFile() = runBlocking<Unit> {
        val m = manager()
        val r = m.backupNow().getOrThrow()
        m.delete(r.id).getOrThrow()
        assertThat(drive.files[r.id]).isNull()
    }

    @Test fun schedule_persistsClampsAndApplies() {
        val m = manager()
        m.updateSchedule(DriveSchedule(periodicEnabled = true, intervalHours = 0, requireCharging = false, keepCount = 0, backupAfterSession = true))
        val s = m.schedule.value
        assertThat(s.intervalHours).isEqualTo(1)
        assertThat(s.keepCount).isEqualTo(1)
        assertThat(prefs.schedule).isEqualTo(s)
        assertThat(scheduler.lastPeriodic).isEqualTo(s)
        m.onSessionEnded()
        assertThat(scheduler.calls).contains("afterSession")
        m.scheduleBackupNow()
        assertThat(scheduler.calls).contains("now")
    }

    @Test fun sessionEnd_ignoredWhenDisabled() {
        val m = manager()
        m.onSessionEnded()
        assertThat(scheduler.calls).doesNotContain("afterSession")
    }

    @Test fun skipIfBusy_doesNotRunConcurrently() = runBlocking<Unit> {
        val m = manager()
        archives.gate = CompletableDeferred()
        val first = async(Dispatchers.IO) { m.backupNow() }
        archives.entered.await()
        // A scheduled run while a backup is in progress is skipped, not queued behind it.
        assertThat(m.runBackup(skipIfBusy = true).getOrThrow()).isNull()
        archives.gate!!.complete(Unit)
        assertThat(first.await().isSuccess).isTrue()
        assertThat(archives.created).hasSize(1)
    }

    @Test fun interruptedUploadResumesOnNextRunWithoutNewArchive() = runBlocking<Unit> {
        val m = manager()
        drive.chunkBudget = 1 // first chunk lands, then Drive "goes down"
        val r1 = m.backupNow()
        assertThat((r1.exceptionOrNull() as DriveBackupException).retryable).isTrue()
        val pending = prefs.pendingUpload!!
        assertThat(java.io.File(pending.path).exists()).isTrue()
        assertThat(m.driveState.value).isInstanceOf(DriveBackupState.Error::class.java)

        drive.chunkBudget = Int.MAX_VALUE
        drive.requests.clear()
        val r2 = m.backupNow().getOrThrow()
        assertThat(archives.created).hasSize(1) // no second archive
        assertThat(drive.requests.count { it == "POST /upload/drive/v3/files" }).isEqualTo(0) // same session
        assertThat(drive.files[r2.id]!!.bytes).isEqualTo(archives.createdBytes.single())
        assertThat(prefs.pendingUpload).isNull()
        assertThat(java.io.File(pending.path).exists()).isFalse()
        assertThat(drive.files[r2.id]!!.appProperties).containsEntry("schema", "3")
    }

    @Test fun uploadSurvivesRepeatedInterruptions() = runBlocking<Unit> {
        val m = manager()
        drive.chunkBudget = 1
        assertThat(m.backupNow().isFailure).isTrue()
        val first = prefs.pendingUpload!!
        drive.chunkBudget = 1 // the resumed run is interrupted again
        assertThat(m.backupNow().isFailure).isTrue()
        assertThat(prefs.pendingUpload!!.sessionUrl).isEqualTo(first.sessionUrl)
        assertThat(java.io.File(first.path).exists()).isTrue()
        drive.chunkBudget = Int.MAX_VALUE
        drive.requests.clear()
        val done = m.backupNow().getOrThrow()
        assertThat(archives.created).hasSize(1)
        assertThat(drive.requests.count { it == "POST /upload/drive/v3/files" }).isEqualTo(0)
        assertThat(drive.files[done.id]!!.bytes).isEqualTo(archives.createdBytes.single())
    }

    @Test fun lastBackupTimeIsSnapshotTimeForResumedUploads() = runBlocking<Unit> {
        val m = manager()
        val snapshot = now
        drive.chunkBudget = 1
        m.backupNow()
        now += 2 * 60 * 60 * 1000 // resumed two hours later
        drive.chunkBudget = Int.MAX_VALUE
        m.backupNow().getOrThrow()
        assertThat((m.driveState.value as DriveBackupState.Idle).lastBackupAt).isEqualTo(snapshot)
    }

    @Test fun stalePendingUploadIsDiscarded() = runBlocking<Unit> {
        val m = manager()
        drive.chunkBudget = 1
        m.backupNow()
        val stale = prefs.pendingUpload!!
        now += DriveBackupManager.PENDING_MAX_AGE_MS + 1
        drive.chunkBudget = Int.MAX_VALUE
        m.backupNow().getOrThrow()
        assertThat(archives.created).hasSize(2)
        assertThat(java.io.File(stale.path).exists()).isFalse()
    }

    @Test fun nonRetryableFailureDiscardsArchive() = runBlocking<Unit> {
        val m = manager()
        drive.quotaExceeded = true
        val r = m.backupNow()
        assertThat((r.exceptionOrNull() as DriveBackupException).retryable).isFalse()
        assertThat(r.exceptionOrNull()!!.message).contains("Drive is full")
        assertThat(prefs.pendingUpload).isNull()
        assertThat(archives.created.single().exists()).isFalse()
    }

    @Test fun cancelRunning_cancelsInProcessBackup() = runBlocking<Unit> {
        val m = manager()
        archives.gate = CompletableDeferred()
        val run = async(Dispatchers.IO) { m.backupNow() }
        archives.entered.await()
        m.cancelRunning()
        val e = run.await().exceptionOrNull() as DriveBackupException
        assertThat(e.cancelled).isTrue()
        assertThat(scheduler.calls).contains("cancelOneOff")
        assertThat(m.driveState.value).isInstanceOf(DriveBackupState.Idle::class.java)
        // The lock was released: another backup can run.
        archives.gate = null
        assertThat(m.backupNow().isSuccess).isTrue()
    }

    @Test fun pruneOnlyDeletesThisInstallationsBackups() = runBlocking<Unit> {
        // Two phones on one Google account share the folder: each keeps its own newest N.
        val a = manager(install = "install-a")
        a.updateSchedule(DriveSchedule(keepCount = 2))
        val aIds = mutableListOf(a.backupNow().getOrThrow().id)
        val folder = drive.folders().single().id
        val otherPhone = (1..3).map { drive.put("fieldtick-backup-other-$it.zip", folder, mapOf("fieldtick" to "1", "installId" to "install-b")) }
        val untagged = drive.put("fieldtick-backup-old.zip", folder, mapOf("fieldtick" to "1"))
        repeat(3) { aIds += a.backupNow().getOrThrow().id }
        val left = drive.backupsIn(folder).map { it.id }
        assertThat(left).containsAtLeastElementsIn(otherPhone.map { it.id })
        assertThat(left).contains(untagged.id)
        assertThat(left.filter { it in aIds }).containsExactlyElementsIn(aIds.takeLast(2))
        assertThat(drive.files[aIds.last()]!!.appProperties).containsEntry("installId", "install-a")
    }

    @Test fun backupNowDropsAStaleInterruptedUploadWhenDataChanged() = runBlocking<Unit> {
        val m = manager()
        drive.chunkBudget = 1
        assertThat(m.backupNow().isFailure).isTrue()
        val stale = prefs.pendingUpload!!
        // A session was recorded after that snapshot: "Backup now" must not upload the old archive.
        now += 60_000
        archives.changedAt = now
        archives.createdAt = now
        drive.chunkBudget = Int.MAX_VALUE
        val done = m.backupNow().getOrThrow()
        assertThat(archives.created).hasSize(2)
        assertThat(drive.files[done.id]!!.bytes).isEqualTo(archives.createdBytes.last())
        assertThat(java.io.File(stale.path).exists()).isFalse()
        assertThat(prefs.pendingUpload).isNull()
    }

    @Test fun periodicRunStillResumesAfterDataChanged() = runBlocking<Unit> {
        val m = manager()
        drive.chunkBudget = 1
        assertThat(m.runBackup(skipIfBusy = true).isFailure).isTrue()
        archives.changedAt = now + 1
        drive.chunkBudget = Int.MAX_VALUE
        drive.requests.clear()
        m.runBackup(skipIfBusy = true).getOrThrow()
        assertThat(archives.created).hasSize(1) // resumed (the next periodic run picks up the change)
        assertThat(drive.requests.count { it == "POST /upload/drive/v3/files" }).isEqualTo(0)
    }

    @Test fun retriesOfARequestedBackupKeepResumingAnArchiveMadeAfterTheRequest() = runBlocking<Unit> {
        val m = manager()
        val requestedAt = now - 1
        drive.chunkBudget = 1
        assertThat(m.runBackup(skipIfBusy = true, freshSince = requestedAt).isFailure).isTrue()
        // Recording continues during the retry (data changes every second), but this archive is newer than the request.
        archives.changedAt = now + 5_000
        now += 10_000
        drive.chunkBudget = Int.MAX_VALUE
        drive.requests.clear()
        m.runBackup(skipIfBusy = true, freshSince = requestedAt).getOrThrow()
        assertThat(archives.created).hasSize(1)
        assertThat(drive.requests.count { it == "POST /upload/drive/v3/files" }).isEqualTo(0)
    }

    @Test fun interruptedUploadIsNotResumedIntoATrashedFolder() = runBlocking<Unit> {
        val m = manager()
        drive.chunkBudget = 1
        assertThat(m.backupNow().isFailure).isTrue()
        val oldFolder = drive.folders().single()
        oldFolder.trashed = true // the user binned "FieldTick Backups" meanwhile
        drive.chunkBudget = Int.MAX_VALUE
        val done = m.backupNow().getOrThrow()
        val live = drive.folders().single { !it.trashed }
        assertThat(live.id).isNotEqualTo(oldFolder.id)
        assertThat(drive.backupsIn(live.id).map { it.id }).containsExactly(done.id)
        assertThat(archives.created).hasSize(2) // fresh archive, fresh session
    }

    @Test fun appPropertiesAreTruncatedToDriveLimit() {
        val long = "x".repeat(300)
        val v = DriveBackupManager.fitProperty("deviceModel", long)
        assertThat((v + "deviceModel").toByteArray().size).isAtMost(124)
        assertThat(DriveBackupManager.fitProperty("k", "short")).isEqualTo("short")
    }
}
