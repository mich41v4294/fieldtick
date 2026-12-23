package app.fieldtick

import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DeviceSettingsSnapshot
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.FirmwareInfo
import app.fieldtick.detector.RestoreReport
import app.fieldtick.detector.radiacode.RadiacodeConnection
import app.fieldtick.engine.DeviceInfo
import app.fieldtick.engine.LinkInfo
import app.fieldtick.engine.SurveyPhase
import app.fieldtick.engine.SurveyState
import app.fieldtick.model.LinkState
import app.fieldtick.session.Target
import app.fieldtick.ui.detectorinfo.toReview
import app.fieldtick.ui.device.FakeSurveyCommands
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Vendor-app hand-off: snapshot → release → (process may die) → return → reconnect → diff → restore. */
@OptIn(ExperimentalCoroutinesApi::class)
class HandOffCoordinatorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val target = Target.Ble("AA:BB", "RC-110-000001")
    private fun identity(fw: String) = DetectorIdentity(
        "radiacode", "RadiaCode", "RC-110", "RC-110-000001", listOf(FirmwareComponent("application", fw, "build $fw")), storageKey = "RC-110-000001",
    )
    private fun snapshot(fw: String, dr1: String, cal: String) = DeviceSettingsSnapshot(
        identity(fw), 1L,
        values = linkedMapOf("reg.DR_LEV1_uR_h" to "$dr1 µR/h", "reg.CHN_TO_keV_A1" to cal, "reg.DISP_ON" to "1"),
        raw = linkedMapOf("reg.DR_LEV1_uR_h" to dr1, "reg.CHN_TO_keV_A1" to cal, "reg.DISP_ON" to "1"),
        restorableKeys = setOf("reg.DR_LEV1_uR_h", "reg.CHN_TO_keV_A1"),
        calibrationKeys = setOf("reg.CHN_TO_keV_A1"),
    )
    private val device = DeviceInfo(
        serial = "RC-110-000001", model = "RC-110", firmware = "4.14", firmwareBuild = "", cpsPerMicroSvH = 77.0,
        storageKey = "RC-110-000001", capabilities = RadiacodeConnection.CAPABILITIES,
    )
    private val connected = SurveyState(phase = SurveyPhase.RUNNING, target = target, device = device, link = LinkInfo(state = LinkState.CONNECTED))

    private class MemStore(override val snapshotsDir: File) : HandOffStore {
        var file: File? = null
        override fun pendingFile(): File? = file?.takeIf { it.isFile }
        override fun setPending(file: File?) { this.file = file }
    }

    private fun TestScope.coordinator(commands: FakeSurveyCommands, survey: MutableStateFlow<SurveyState>, store: HandOffStore) =
        HandOffCoordinator(
            commands = { commands }, survey = { survey }, store = store, scope = backgroundScope, savedTarget = { target },
            now = { 1234L }, io = StandardTestDispatcher(testScheduler),
        )

    @Test fun releaseReturnDiffAndRestore() = runTest {
        val commands = FakeSurveyCommands()
        val survey = MutableStateFlow(connected)
        val store = MemStore(tmp.newFolder("device-snapshots"))
        commands.detectorAnswers[DetectorCommand.ReadSettingsSnapshot.javaClass] = snapshot("4.14", "250", "1065353216")

        val c = coordinator(commands, survey, store)
        val file = c.begin().getOrThrow()
        assertThat(file.name).isEqualTo("RC-110-000001-1234.txt")
        assertThat(file.readText()).contains("raw:reg.DR_LEV1_uR_h=250")
        assertThat(commands.calls).contains("release")
        assertThat(c.state.value.pending).isTrue()
        assertThat(c.state.value.toReview()!!.pending).isTrue()

        // The vendor app's update killed FieldTick: a new process restores the pending hand-off from the file.
        survey.value = SurveyState()
        val c2 = coordinator(commands, survey, store)
        c2.load()
        assertThat(c2.state.value.pending).isTrue()
        assertThat(c2.state.value.firmwareBefore).isEqualTo("4.14")

        // Back in FieldTick: reconnect (start), wait for the same detector, re-read and compare.
        commands.detectorAnswers[DetectorCommand.ReadSettingsSnapshot.javaClass] = snapshot("4.16", "100", "1077936128")
        commands.detectorAnswers[DetectorCommand.ReadFirmwareInfo.javaClass] =
            FirmwareInfo(listOf(FirmwareComponent("application", "4.16")))
        // Only when the user says the vendor app is done (a glance back mid-update must not grab the link).
        runCurrent()
        assertThat(commands.calls).doesNotContain("start:$target")
        c2.checkNow()
        runCurrent()
        assertThat(commands.calls).contains("start:$target")
        assertThat(c2.state.value.checking).isTrue()
        survey.value = connected.copy(device = device.copy(firmware = "4.16"))
        advanceTimeBy(1_000); runCurrent()
        val s = c2.state.value
        assertThat(s.error).isNull()
        assertThat(s.pending).isFalse()
        assertThat(s.firmwareBefore).isEqualTo("4.14")
        assertThat(s.firmwareAfter).isEqualTo("4.16")
        assertThat(s.firmwareChanged).isTrue()
        assertThat(s.changes!!.map { it.key }).containsExactly("reg.DR_LEV1_uR_h", "reg.CHN_TO_keV_A1")
        assertThat(s.changes!!.single { it.key == "reg.CHN_TO_keV_A1" }.calibration).isTrue()
        assertThat(store.pendingFile()).isNull()
        val review = s.toReview()!!
        assertThat(review.restorableSettings).isEqualTo(1)
        assertThat(review.restorableCalibration).isEqualTo(1)

        // One tap: thresholds/settings only; calibration needs the second confirmation.
        commands.detectorAnswers[DetectorCommand.RestoreSettings::class.java] = RestoreReport(written = listOf("reg.DR_LEV1_uR_h"))
        commands.detectorAnswers[DetectorCommand.ReadSettingsSnapshot.javaClass] = snapshot("4.16", "250", "1077936128")
        c2.restore(includeCalibration = false).getOrThrow()
        val first = commands.executed.filterIsInstance<DetectorCommand.RestoreSettings>().single()
        assertThat(first.keys).containsExactly("reg.DR_LEV1_uR_h")
        assertThat(first.requires).doesNotContain(app.fieldtick.detector.Capability.CALIBRATION_WRITE)
        assertThat(c2.state.value.changes!!.map { it.key }).containsExactly("reg.CHN_TO_keV_A1")
        assertThat(c2.state.value.toReview()!!.restoredCount).isEqualTo(1)

        c2.restore(includeCalibration = true).getOrThrow()
        val second = commands.executed.filterIsInstance<DetectorCommand.RestoreSettings>().last()
        assertThat(second.keys).containsExactly("reg.CHN_TO_keV_A1")
        assertThat(second.requires).contains(app.fieldtick.detector.Capability.CALIBRATION_WRITE)

        c2.dismiss()
        assertThat(c2.state.value.toReview()).isNull()
        assertThat(file.exists()).isTrue() // the snapshot stays (backed up with the data)
    }

    @Test fun snapshotFailureReleasesNothingAndReports() = runTest {
        val commands = FakeSurveyCommands()
        val c = coordinator(commands, MutableStateFlow(connected), MemStore(tmp.newFolder("s")))
        assertThat(c.begin().isFailure).isTrue()
        assertThat(commands.calls).doesNotContain("release")
        assertThat(c.state.value.error).isNotNull()
    }

    @Test fun detectorThatDoesNotComeBackIsReleasedAgainAndStaysPending() = runTest {
        val commands = FakeSurveyCommands()
        val survey = MutableStateFlow(connected)
        commands.detectorAnswers[DetectorCommand.ReadSettingsSnapshot.javaClass] = snapshot("4.14", "250", "1065353216")
        val c = coordinator(commands, survey, MemStore(tmp.newFolder("t")))
        c.begin().getOrThrow()
        survey.value = SurveyState()
        c.checkNow()
        advanceTimeBy(HandOffCoordinator.RECONNECT_TIMEOUT_MS + 1_000); runCurrent()
        assertThat(commands.calls.filter { it == "release" }).hasSize(2)
        assertThat(c.state.value.pending).isTrue()
        assertThat(c.state.value.checking).isFalse()
        assertThat(c.state.value.error).isNotNull()
    }
}
