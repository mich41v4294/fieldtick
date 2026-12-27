package app.fieldtick.data.backup

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.data.T0
import app.fieldtick.data.TestGraph
import app.fieldtick.data.db.FieldTickDatabase
import app.fieldtick.data.settings.SettingsRepository
import app.fieldtick.detector.calibration.CalibrationBook
import app.fieldtick.detector.calibration.CalibrationJson
import app.fieldtick.detector.calibration.CalibrationOrigin
import app.fieldtick.detector.calibration.CalibrationRecord
import app.fieldtick.detector.calibration.DeviceCalibration
import app.fieldtick.detector.calibration.DriftEntry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
class EnergyCalibrationBackupTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val scopes = mutableListOf<CoroutineScope>()

    @After fun tearDown() = scopes.forEach { it.cancel() }

    private fun rec(id: String, version: Int, at: Long, a1: Double = 3.0) = CalibrationRecord(
        id = id, version = version, createdWallMs = at, origin = CalibrationOrigin.WIZARD,
        coefficients = listOf(0.5, a1, 0.0), channels = 1024,
    )

    private fun device(vararg r: CalibrationRecord, active: List<String> = emptyList(), original: List<Double>? = null, drift: List<DriftEntry> = emptyList()) =
        DeviceCalibration("RC-110-1", history = r.toList(), activeStack = active, deviceOriginal = original, deviceOriginalWallMs = original?.let { T0 }, drift = drift)

    private fun book(d: DeviceCalibration) = CalibrationBook(mapOf(d.deviceKey to d))

    @Test fun mergeKeepsTheDevicesActiveCalibrationAndAddsTheMissingRecords() {
        val mine = book(device(rec("a", 1, 100), rec("b", 2, 200), active = listOf("b")))
        val theirs = book(device(rec("a", 1, 100), rec("c", 2, 300, a1 = 3.1), active = listOf("c")))
        val merged = EnergyCalibrationBackup.merge(mine, theirs)["RC-110-1"]
        // Not clobbered: "b" stays the active calibration although the archive had "c" active.
        assertThat(merged.active!!.id).isEqualTo("b")
        assertThat(merged.history.map { it.id }).containsExactly("a", "b", "c").inOrder()
        // "c" had version 2 in the archive but 2 is taken here: it becomes 3, so versions stay unique.
        assertThat(merged.history.map { it.version }).containsExactly(1, 2, 3).inOrder()
        assertThat(merged.nextVersion).isEqualTo(4)
    }

    @Test fun aRecordOnBothSidesIsKeptOnceAndTheNewerHistoryWins() {
        val mine = book(device(rec("a", 1, 100)))
        val theirs = book(device(rec("a", 1, 100), rec("b", 2, 200), rec("c", 3, 300)))
        val merged = EnergyCalibrationBackup.merge(mine, theirs)["RC-110-1"]
        assertThat(merged.history.map { it.id }).containsExactly("a", "b", "c").inOrder()
        assertThat(merged.history.map { it.version }).containsExactly(1, 2, 3).inOrder()
        assertThat(merged.active).isNull()
    }

    @Test fun aDetectorOnlyTheArchiveKnowsIsTakenAsItIsAndOursStays() {
        val other = DeviceCalibration("SC-2", history = listOf(rec("x", 1, 50)), activeStack = listOf("x"))
        val mine = book(device(rec("a", 1, 100), active = listOf("a")))
        val merged = EnergyCalibrationBackup.merge(mine, CalibrationBook(mapOf("SC-2" to other)))
        assertThat(merged.devices.keys).containsExactly("RC-110-1", "SC-2")
        assertThat(merged["SC-2"]).isEqualTo(other)
        assertThat(merged["RC-110-1"]).isEqualTo(mine["RC-110-1"])
    }

    @Test fun theDetectorsOriginalCoefficientsAreNeverReplacedButFilledInForANewDetector() {
        val theirsOriginal = listOf(1.0, 2.0, 0.0)
        val withOriginal = book(device(rec("a", 1, 100), original = listOf(9.0, 9.0)))
        val theirs = book(device(rec("b", 1, 200), original = theirsOriginal))
        assertThat(EnergyCalibrationBackup.merge(withOriginal, theirs)["RC-110-1"].deviceOriginal).containsExactly(9.0, 9.0).inOrder()
        val empty = CalibrationBook(mapOf("RC-110-1" to DeviceCalibration("RC-110-1")))
        assertThat(EnergyCalibrationBackup.merge(empty, theirs)["RC-110-1"].deviceOriginal).isEqualTo(theirsOriginal)
    }

    @Test fun driftReadingsAreUnionedByTime() {
        val mine = book(device(rec("a", 1, 1), drift = listOf(DriftEntry(10, 0.5, 0.1, 1), DriftEntry(20, 0.6, 0.1, 1))))
        val theirs = book(device(rec("a", 1, 1), drift = listOf(DriftEntry(20, 0.6, 0.1, 1), DriftEntry(5, 0.4, 0.1, 0))))
        assertThat(EnergyCalibrationBackup.merge(mine, theirs)["RC-110-1"].drift.map { it.wallMs }).containsExactly(5L, 10L, 20L).inOrder()
    }

    @Test fun mergeIntoWritesTheMergedFileAndRefusesAnythingThatIsNotACalibrationFile() {
        val dir = kotlin.io.path.createTempDirectory("calbackup").toFile()
        try {
            val current = File(dir, EnergyCalibrationBackup.FILE_NAME).apply { writeText(CalibrationJson.encode(book(device(rec("a", 1, 100), active = listOf("a"))))) }
            val incoming = File(dir, "in.json").apply { writeText(CalibrationJson.encode(book(device(rec("b", 1, 200))))) }
            assertThat(EnergyCalibrationBackup.mergeInto(current, incoming)).isTrue()
            val merged = CalibrationJson.decode(current.readText())!!["RC-110-1"]
            assertThat(merged.history.map { it.id }).containsExactly("a", "b").inOrder()
            assertThat(merged.active!!.id).isEqualTo("a")
            val junk = File(dir, "junk.json").apply { writeText("not json") }
            val before = current.readText()
            assertThat(EnergyCalibrationBackup.mergeInto(current, junk)).isFalse()
            assertThat(current.readText()).isEqualTo(before)
            // No file on this device yet: the archive's calibration is simply adopted.
            val fresh = File(dir, "fresh/${EnergyCalibrationBackup.FILE_NAME}").apply { parentFile!!.mkdirs() }
            assertThat(EnergyCalibrationBackup.mergeInto(fresh, incoming)).isTrue()
            assertThat(CalibrationJson.decode(fresh.readText())!!["RC-110-1"].history.map { it.id }).containsExactly("b")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun backupCarriesTheCalibrationFileWithAVersionAndRestoreMergesIt() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "cal.preferences_pb") }, null)
        val file = File(ctx.filesDir, EnergyCalibrationBackup.FILE_NAME)
        file.writeText(CalibrationJson.encode(book(device(rec("a", 1, 100), rec("b", 2, 200), active = listOf("b")))))
        val src = BackupSource(ctx, g.db, settings, g.files, Dispatchers.IO) { T0 }

        val archive = src.createBackup()
        assertThat(archive.manifest.calibrationDevices).isEqualTo(1)
        assertThat(archive.manifest.calibrationFormat).isEqualTo(CalibrationJson.VERSION)
        ZipFile(archive.file).use { z -> assertThat(z.entries().toList().map { it.name }).contains("energy-calibration.json") }

        // After the backup, this device calibrated again (record "c" active) and the archive's "b" is only history there.
        file.writeText(CalibrationJson.encode(book(device(rec("a", 1, 100), rec("c", 2, 300), active = listOf("c")))))
        val later = BackupSource(ctx, g.db, settings, g.files, Dispatchers.IO) { T0 + 3_600_000 }
        assertThat(later.stageRestore(archive.file).calibrationFormat).isEqualTo(CalibrationJson.VERSION)
        g.close()
        assertThat(PendingRestore.confirm(ctx, T0 + 3_600_000)).isTrue()
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isTrue()

        val merged = CalibrationJson.decode(file.readText())!!["RC-110-1"]
        assertThat(merged.active!!.id).isEqualTo("c")
        assertThat(merged.history.map { it.id }).containsExactly("a", "c", "b")
        assertThat(merged.history.map { it.version }.toSet()).hasSize(3)
    }

    @Test fun anArchiveWithoutCalibrationsLeavesTheDevicesFileAlone() = runBlocking<Unit> {
        val g = TestGraph(db = FieldTickDatabase.build(ctx))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = scope) { File(ctx.filesDir, "cal2.preferences_pb") }, null)
        val file = File(ctx.filesDir, EnergyCalibrationBackup.FILE_NAME)
        file.delete()
        val src = BackupSource(ctx, g.db, settings, g.files, Dispatchers.IO) { T0 }
        val archive = src.createBackup()
        assertThat(archive.manifest.calibrationFormat).isEqualTo(0)
        ZipFile(archive.file).use { z -> assertThat(z.entries().toList().map { it.name }).doesNotContain("energy-calibration.json") }
        val mine = CalibrationJson.encode(book(device(rec("a", 1, 100), active = listOf("a"))))
        file.writeText(mine)
        BackupSource(ctx, g.db, settings, g.files, Dispatchers.IO) { T0 + 3_600_000 }.stageRestore(archive.file)
        g.close()
        PendingRestore.confirm(ctx, T0 + 3_600_000)
        assertThat(PendingRestore.applyIfPresent(ctx, photosDir = g.files.photosDir)).isTrue()
        assertThat(file.readText()).isEqualTo(mine)
    }
}
