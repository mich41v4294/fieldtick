package app.fieldtick.drive.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import app.fieldtick.drive.DriveBackupManager
import app.fieldtick.drive.DriveClientConfig
import app.fieldtick.drive.DrivePrefs
import app.fieldtick.drive.DriveSchedule
import app.fieldtick.drive.FakeArchives
import app.fieldtick.drive.FakeAuth
import app.fieldtick.drive.FakeDrive
import app.fieldtick.drive.FakeScheduler
import app.fieldtick.drive.api.DriveApi
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class DriveBackupWorkTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val drive = FakeDrive()
    private val auth = FakeAuth()

    @Before fun setUp() {
        drive.start()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
    }

    @After fun tearDown() {
        DriveBackupManager.setInstanceForTests(null)
        drive.stop()
    }

    private fun installManager(
        api: DriveApi = DriveApi(OkHttpClient(), auth, baseUrl = drive.baseUrl, chunkSize = DriveApi.CHUNK_GRANULARITY, maxAttempts = 2, sleeper = {}),
        archives: FakeArchives = FakeArchives(),
    ) =
        DriveBackupManager(
            configResult = DriveClientConfig.parse("123-abc.apps.googleusercontent.com"),
            auth = auth,
            api = api,
            archives = archives,
            prefs = DrivePrefs(ctx.getSharedPreferences("drive-work-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }),
            scheduler = FakeScheduler(),
            workDir = tmp.newFolder(),
            appProperties = { emptyMap() },
            installId = { "install-under-test" },
            scope = CoroutineScope(Dispatchers.Unconfined),
        ).also { DriveBackupManager.setInstanceForTests(it) }

    private fun worker(trigger: String, attempt: Int = 0) = TestListenableWorkerBuilder<DriveBackupWorker>(ctx)
        .setInputData(workDataOf(DriveBackupWorker.KEY_TRIGGER to trigger))
        .setRunAttemptCount(attempt)
        .build()

    // ------------------------------------------------------------ worker

    @Test fun worker_uploadsBackup() = runBlocking<Unit> {
        val m = installManager()
        val result = worker(DriveBackupWorker.TRIGGER_PERIODIC).doWork()
        assertThat(result).isEqualTo(ListenableWorker.Result.success())
        assertThat(drive.backupsIn(drive.folders().single().id)).hasSize(1)
        assertThat(m.driveState.value).isInstanceOf(app.fieldtick.drive.DriveBackupState.Idle::class.java)
    }

    @Test fun worker_userTriggeredRunToleratesForegroundRefusal() = runBlocking<Unit> {
        installManager()
        // TestListenableWorkerBuilder has no foreground updater; setForeground failing must not fail the work.
        assertThat(worker(DriveBackupWorker.TRIGGER_NOW).doWork()).isEqualTo(ListenableWorker.Result.success())
    }

    @Test fun worker_oneOffRequestWhileAnotherBackupRunsIsRetriedNotReportedAsDone() = runBlocking<Unit> {
        val archives = FakeArchives().apply { gate = kotlinx.coroutines.CompletableDeferred() }
        val m = installManager(archives = archives)
        // A periodic backup holds the lock (still building its archive).
        val periodic = launch(Dispatchers.IO) { m.runBackup(skipIfBusy = false) }
        archives.entered.await()
        assertThat(worker(DriveBackupWorker.TRIGGER_AFTER_SESSION).doWork()).isEqualTo(ListenableWorker.Result.retry())
        assertThat(worker(DriveBackupWorker.TRIGGER_NOW).doWork()).isEqualTo(ListenableWorker.Result.retry())
        // A periodic run simply waits for its next period.
        assertThat(worker(DriveBackupWorker.TRIGGER_PERIODIC).doWork()).isEqualTo(ListenableWorker.Result.success())
        archives.gate!!.complete(Unit)
        periodic.join()
    }

    @Test fun worker_signedOutFails() = runBlocking<Unit> {
        auth.signedIn = false
        installManager()
        assertThat(worker(DriveBackupWorker.TRIGGER_PERIODIC).doWork()).isInstanceOf(ListenableWorker.Result.Failure::class.java)
        assertThat(drive.requests).isEmpty()
    }

    @Test fun worker_transientErrorRetriesThenGivesUp() = runBlocking<Unit> {
        installManager()
        drive.stop() // nothing listening: connection refused → retryable
        assertThat(worker(DriveBackupWorker.TRIGGER_PERIODIC, attempt = 0).doWork()).isEqualTo(ListenableWorker.Result.retry())
        assertThat(worker(DriveBackupWorker.TRIGGER_PERIODIC, attempt = DriveBackupWorker.MAX_ATTEMPTS).doWork())
            .isInstanceOf(ListenableWorker.Result.Failure::class.java)
    }

    @Test fun worker_revokedGrantFailsPermanently() = runBlocking<Unit> {
        auth.revoked = true
        installManager()
        assertThat(worker(DriveBackupWorker.TRIGGER_AFTER_SESSION).doWork()).isInstanceOf(ListenableWorker.Result.Failure::class.java)
    }

    @Test fun productionSingleton_withoutClientIdIsNotConfigured() = runBlocking<Unit> {
        DriveBackupManager.setInstanceForTests(null)
        val m = DriveBackupManager.install(ctx)
        assertThat(m).isSameInstanceAs(DriveBackupManager.get(ctx))
        assertThat(app.fieldtick.data.FieldTickData.get(ctx).backupManager).isSameInstanceAs(m)
        val state = m.driveState.value as app.fieldtick.drive.DriveBackupState.NotConfigured
        assertThat(state.reason).contains("fieldtick.drive.clientId")
        assertThat(m.isAvailable).isFalse()
        assertThat(worker(DriveBackupWorker.TRIGGER_PERIODIC).doWork()).isInstanceOf(ListenableWorker.Result.Failure::class.java)
        val guide = app.fieldtick.drive.DriveSetupGuide.markdown(ctx)
        assertThat(guide).contains("Custom URI scheme")
        assertThat(guide).contains(ctx.packageName)
        assertThat(guide).doesNotContain("{{")
    }

    @Test fun foregroundInfo_usesDataSyncType() {
        val info = DriveBackupWorker.foregroundInfo(ctx, 0.5f)
        assertThat(info.foregroundServiceType).isEqualTo(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertThat(info.notification.channelId).isEqualTo(DriveBackupWorker.CHANNEL_ID)
    }

    // ------------------------------------------------------------ scheduler

    private fun infos(name: String): List<WorkInfo> = WorkManager.getInstance(ctx).getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS)

    @Test fun scheduler_periodicWithDefaultConstraints() {
        val s = WorkManagerBackupScheduler(ctx)
        s.applyPeriodic(DriveSchedule())
        val info = infos(WorkManagerBackupScheduler.WORK_PERIODIC).single()
        assertThat(info.state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(info.constraints.requiresCharging()).isTrue()
        assertThat(info.periodicityInfo!!.repeatIntervalMillis).isEqualTo(TimeUnit.HOURS.toMillis(24))
    }

    @Test fun scheduler_updatePeriodicKeepsSingleWorkAndCanDisable() {
        val s = WorkManagerBackupScheduler(ctx)
        s.applyPeriodic(DriveSchedule())
        s.applyPeriodic(DriveSchedule(requireUnmetered = false, requireCharging = false, intervalHours = 12))
        val info = infos(WorkManagerBackupScheduler.WORK_PERIODIC).single { !it.state.isFinished }
        assertThat(info.constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(info.constraints.requiresCharging()).isFalse()
        assertThat(info.periodicityInfo!!.repeatIntervalMillis).isEqualTo(TimeUnit.HOURS.toMillis(12))
        s.applyPeriodic(DriveSchedule(periodicEnabled = false))
        assertThat(infos(WorkManagerBackupScheduler.WORK_PERIODIC).all { it.state == WorkInfo.State.CANCELLED }).isTrue()
    }

    @Test fun scheduler_oneOffRequests() {
        val s = WorkManagerBackupScheduler(ctx)
        s.enqueueNow()
        s.enqueueNow() // KEEP: no duplicate
        assertThat(infos(WorkManagerBackupScheduler.WORK_NOW).count { !it.state.isFinished }).isEqualTo(1)
        assertThat(infos(WorkManagerBackupScheduler.WORK_NOW).single().constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)

        s.enqueueAfterSession(DriveSchedule())
        val after = infos(WorkManagerBackupScheduler.WORK_AFTER_SESSION).single()
        assertThat(after.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)
        assertThat(after.initialDelayMillis).isEqualTo(TimeUnit.MINUTES.toMillis(WorkManagerBackupScheduler.AFTER_SESSION_DELAY_MIN))

        s.cancelAll()
        assertThat(infos(WorkManagerBackupScheduler.WORK_NOW).all { it.state == WorkInfo.State.CANCELLED }).isTrue()
        assertThat(infos(WorkManagerBackupScheduler.WORK_AFTER_SESSION).all { it.state == WorkInfo.State.CANCELLED }).isTrue()
    }
}
