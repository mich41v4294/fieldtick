package app.fieldtick.detector.calibration

import app.fieldtick.detector.Capabilities
import app.fieldtick.detector.Capability
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.SettingGroup
import app.fieldtick.detector.SpectrumInfo
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CalibrationStoreTest {
    private class MemoryStorage(var text: String? = null) : CalibrationStorage {
        var writes = 0
        override fun read() = text
        override fun write(text: String) { this.text = text; writes++ }
    }

    private var ids = 0
    private var now = 1_000L
    private fun store(storage: CalibrationStorage) = CalibrationStore(storage, { now++ }, { "id${ids++}" })

    private fun template(coef: List<Double>, channels: Int = 1024) = CalibrationRecord(
        id = "", version = 0, createdWallMs = 0, origin = CalibrationOrigin.WIZARD, coefficients = coef, coefficientSigma = listOf(0.1, 0.001, 1e-7),
        channels = channels, peaks = listOf(CalibrationPeakRecord(226.0, 0.1, 661.7, "Cs-137")), rmsResidualKeV = 0.4, rSquared = 0.99999,
        warnings = listOf("NARROW_RANGE"), sources = listOf("cs137"), deviceCoefficients = listOf(-5.0, 3.0, 0.0),
    )

    @Test fun `applied calibrations are versioned, persisted and read back`() {
        val mem = MemoryStorage()
        val s = store(mem)
        val v1 = s.apply("rc:1", s.newRecord("rc:1", template(listOf(-6.0, 2.95, 2e-5))))
        val v2 = s.apply("rc:1", s.newRecord("rc:1", template(listOf(-5.0, 2.96, 1e-5))))
        assertThat(v1.active!!.version).isEqualTo(1)
        assertThat(v2.active!!.version).isEqualTo(2)
        assertThat(s.override("rc:1", 1024)).containsExactly(-5.0, 2.96, 1e-5).inOrder()

        val reopened = store(mem)
        assertThat(reopened.of("rc:1")).isEqualTo(s.of("rc:1"))
        assertThat(reopened.of("rc:1").history.map { it.version }).containsExactly(1, 2).inOrder()
        assertThat(reopened.of("rc:1").active!!.peaks.single().label).isEqualTo("Cs-137")
    }

    @Test fun `override applies only to the same detector and channel count`() {
        val s = store(MemoryStorage())
        s.apply("rc:1", s.newRecord("rc:1", template(listOf(-6.0, 2.95, 2e-5))))
        assertThat(s.override("rc:2", 1024)).isNull()
        assertThat(s.override("rc:1", 2048)).isNull()
        assertThat(s.override("rc:1", 1024)).isNotNull()
        assertThat(SpectrumCalibrationSource.None.override("rc:1", 1024)).isNull()
    }

    @Test fun `undo steps back through applied versions and ends at the detector's own calibration`() {
        val mem = MemoryStorage()
        val s = store(mem)
        s.apply("d", s.newRecord("d", template(listOf(1.0, 2.0))))
        s.apply("d", s.newRecord("d", template(listOf(3.0, 4.0))))
        assertThat(s.undo("d").active!!.version).isEqualTo(1)
        assertThat(s.undo("d").active).isNull()
        assertThat(s.undo("d").canUndo).isFalse()
        assertThat(s.override("d", 1024)).isNull()
        // History is kept: version 2 can be made active again, and the next number does not repeat.
        assertThat(s.of("d").history).hasSize(2)
        assertThat(s.reactivate("d", s.of("d").history[1].id).active!!.version).isEqualTo(2)
        assertThat(s.newRecord("d", template(listOf(1.0, 1.0))).version).isEqualTo(3)
        // Persisted state includes the undo stack.
        assertThat(store(mem).of("d").active!!.version).isEqualTo(2)
    }

    @Test fun `using the detector's own calibration drops the override but keeps history`() {
        val s = store(MemoryStorage())
        s.apply("d", s.newRecord("d", template(listOf(1.0, 2.0))))
        s.useDeviceCalibration("d")
        assertThat(s.override("d", 1024)).isNull()
        assertThat(s.of("d").history).hasSize(1)
    }

    @Test fun `the first device write keeps the original coefficients and later writes do not replace them`() {
        val s = store(MemoryStorage())
        s.apply("d", s.newRecord("d", template(listOf(1.0, 2.0, 0.0))))
        val w1 = s.newRecord("d", template(listOf(-6.0, 2.95, 2e-5)).copy(origin = CalibrationOrigin.DEVICE_WRITE))
        s.recordDeviceWrite("d", w1, before = listOf(-5.0, 3.0, 0.0))
        assertThat(s.of("d").deviceOriginal).containsExactly(-5.0, 3.0, 0.0).inOrder()
        assertThat(s.of("d").active).isNull() // the detector now holds the values itself
        val w2 = s.newRecord("d", template(listOf(-6.1, 2.96, 1e-5)).copy(origin = CalibrationOrigin.DEVICE_WRITE))
        s.recordDeviceWrite("d", w2, before = listOf(-6.0, 2.95, 2e-5))
        assertThat(s.of("d").deviceOriginal).containsExactly(-5.0, 3.0, 0.0).inOrder()
        val back = s.newRecord("d", template(listOf(-5.0, 3.0, 0.0)).copy(origin = CalibrationOrigin.DEVICE_RESTORE))
        s.recordDeviceRestore("d", back)
        assertThat(s.of("d").deviceOriginal).isNull()
        assertThat(s.of("d").history.map { it.origin }).containsExactly(
            CalibrationOrigin.WIZARD, CalibrationOrigin.DEVICE_WRITE, CalibrationOrigin.DEVICE_WRITE, CalibrationOrigin.DEVICE_RESTORE,
        ).inOrder()
    }

    @Test fun `a backup taken before a write that then fails can be dropped, an existing one is never replaced`() {
        val s = store(MemoryStorage())
        assertThat(s.backupDeviceOriginal("d", listOf(-5.0, 3.0, 0.0))).isEqualTo(BackupResult.CREATED)
        assertThat(s.backupDeviceOriginal("d", listOf(9.0, 9.0, 9.0))).isEqualTo(BackupResult.ALREADY_KEPT)
        assertThat(s.of("d").deviceOriginal).containsExactly(-5.0, 3.0, 0.0).inOrder()
        s.dropDeviceOriginal("d")
        assertThat(s.of("d").deviceOriginal).isNull()
    }

    @Test fun `a backup that cannot be saved is reported and not kept in memory`() {
        val failing = object : CalibrationStorage {
            var fail = true
            override fun read(): String? = null
            override fun write(text: String) { if (fail) throw java.io.IOException("disk full") }
        }
        val s = store(failing)
        assertThat(s.backupDeviceOriginal("d", listOf(-5.0, 3.0, 0.0))).isEqualTo(BackupResult.NOT_SAVED)
        assertThat(s.of("d").deviceOriginal).isNull()
        assertThat(s.saveFailed.value).isTrue()
        failing.fail = false
        assertThat(s.backupDeviceOriginal("d", listOf(-5.0, 3.0, 0.0))).isEqualTo(BackupResult.CREATED)
        assertThat(s.saveFailed.value).isFalse()
    }

    @Test fun `a corrupt file starts empty and is kept for the caller instead of being lost`() {
        val mem = MemoryStorage("{not json")
        val s = store(mem)
        assertThat(s.loadFailed).isTrue()
        assertThat(s.unreadableText).isEqualTo("{not json")
        assertThat(s.of("d").history).isEmpty()
        assertThat(mem.writes).isEqualTo(0)
    }

    @Test fun `a damaged entry is skipped, the rest of the file survives`() {
        val text = """{"format":"fieldtick.energy-calibration","version":2,"devices":{
            "good":{"history":[{"id":"a","version":1,"origin":"WIZARD","createdWallMs":5,"coefficients":[1.0,2.0],"channels":1024}],"active":["a","gone"]},
            "bad":{"history":[{"id":"b","version":1,"origin":"WIZARD","coefficients":["x"],"channels":1024}],"active":["b"]},
            "worse":"not an object"}}"""
        val r = store(MemoryStorage(text))
        assertThat(r.loadFailed).isFalse()
        assertThat(r.of("good").active!!.coefficients).containsExactly(1.0, 2.0).inOrder()
        assertThat(r.of("good").activeStack).containsExactly("a") // an id with no record is dropped
        assertThat(r.of("bad").history).isEmpty()
        assertThat(r.of("bad").active).isNull()
        assertThat(r.of("worse").history).isEmpty()
    }

    @Test fun `a v1 file moves the wizard's channel-centre coefficients to the stored lower-edge convention only`() {
        // v1 kept fitted coefficients with channel i centred at i; v2 stores them like the detector: e(x) = c(x − ½).
        val text = """{"format":"fieldtick.energy-calibration","version":1,"devices":{
            "d":{"history":[
                {"id":"w","version":1,"origin":"WIZARD","createdWallMs":5,"coefficients":[-4.0,2.9,3.0e-5],"channels":1024,"deviceCoefficients":[-6.0,2.95,2.0e-5]},
                {"id":"x","version":2,"origin":"DEVICE_WRITE","createdWallMs":6,"coefficients":[-5.0,2.9,1.0e-5],"channels":1024}],
                "active":["w"],"deviceOriginal":[-6.0,2.95,2.0e-5]}}}"""
        val mem = MemoryStorage(text)
        val r = store(mem)
        val w = r.of("d").history.first { it.id == "w" }
        assertThat(w.coefficients[0]).isWithin(1e-12).of(-4.0 - 2.9 / 2 + 3.0e-5 / 4)
        assertThat(w.coefficients[1]).isWithin(1e-12).of(2.9 - 3.0e-5)
        assertThat(w.coefficients[2]).isWithin(1e-15).of(3.0e-5)
        // Device-native lists are what the detector holds: unchanged.
        assertThat(w.deviceCoefficients).containsExactly(-6.0, 2.95, 2.0e-5).inOrder()
        assertThat(r.of("d").deviceOriginal).containsExactly(-6.0, 2.95, 2.0e-5).inOrder()
        assertThat(r.of("d").history.first { it.id == "x" }.coefficients).containsExactly(-5.0, 2.9, 1.0e-5).inOrder()
        // Saved again as v2, it is not converted a second time.
        r.addDrift("d", DriftEntry(7, 0.1, 0.2, 1))
        assertThat(mem.text).contains("\"version\":2")
        assertThat(store(mem).of("d").history.first { it.id == "w" }.coefficients).isEqualTo(w.coefficients)
    }

    @Test fun `the active record and staleness are reported for saved spectra`() {
        val mem = MemoryStorage()
        val s = store(mem)
        val made = listOf(-6.0, 2.95, 2.0e-5)
        val rec = s.apply("d", s.newRecord("d", template(listOf(-5.0, 2.9, 1.0e-5)).copy(deviceCoefficients = made))).active!!
        assertThat(s.activeRecord("d", 1024)).isEqualTo(rec)
        assertThat(s.activeRecord("d", 256)).isNull()
        // float32 round trip of the same values is not a change; another value is.
        assertThat(isStale(rec, made.map { it.toFloat().toDouble() })).isFalse()
        assertThat(isStale(rec, listOf(-6.0, 2.96, 2.0e-5))).isTrue()
        assertThat(isStale(rec, null)).isFalse()
        assertThat(isStale(rec.copy(deviceCoefficients = null), made)).isFalse()
    }

    @Test fun `a failed save is observable and can be retried`() {
        val flaky = object : CalibrationStorage {
            var fail = true
            var text: String? = null
            override fun read(): String? = text
            override fun write(text: String) { if (fail) throw java.io.IOException("disk full"); this.text = text }
        }
        val s = store(flaky)
        s.apply("d", s.newRecord("d", template(listOf(-5.0, 2.9, 1.0e-5))))
        assertThat(s.saveFailed.value).isTrue()
        assertThat(s.retrySave()).isFalse()
        flaky.fail = false
        assertThat(s.retrySave()).isTrue()
        assertThat(s.saveFailed.value).isFalse()
        assertThat(store(flaky).of("d").active).isNotNull()
    }

    @Test fun `a detector with a cubic calibration is never written`() {
        val cubic = caps(Capability.SETTINGS_BACKUP, Capability.ENERGY_CALIBRATION_WRITE, degree = 3)
        val d = CalibrationDeviceWrite.plan(cubic, identity, listOf(-5.0, 2.9, 1.0e-5), 1024, true, listOf(3.0, 1.4, 2.0e-5, 1.0e-8))
        assertThat(refusal(d)).isEqualTo(WriteRefusal.CUBIC_DEVICE)
        assertThat(refusal(CalibrationDeviceWrite.planRestoreOriginal(cubic, identity, listOf(3.0, 1.4, 2.0e-5, 1.0e-8), 1024, true))).isEqualTo(WriteRefusal.CUBIC_DEVICE)
    }

    @Test fun `drift log is capped and persisted`() {
        val mem = MemoryStorage()
        val s = store(mem)
        repeat(210) { s.addDrift("d", DriftEntry(it.toLong(), 1.0, 0.5, 0)) }
        assertThat(s.of("d").drift).hasSize(200)
        assertThat(store(mem).of("d").drift.first().wallMs).isEqualTo(10L)
    }

    // ---- driver write gating --------------------------------------------------------------------------

    private val identity = DetectorIdentity(
        driverId = "radiacode", vendor = "Scientific Instruments", model = "RC-110", serial = "RC-110-000001",
        firmware = listOf(FirmwareComponent("application", "4.12")), storageKey = "radiacode:RC-110-000001",
    )
    private fun caps(vararg extra: Capability, degree: Int = 2) =
        Capabilities(supported = setOf(Capability.SPECTRUM, *extra), nominalReadingIntervalMs = 500, spectrum = SpectrumInfo(1024, degree))
    private val writable = caps(Capability.SETTINGS_BACKUP, Capability.ENERGY_CALIBRATION_WRITE)
    private val good = listOf(-6.0, 2.95, 2e-5)
    private val device = listOf(-5.0, 3.0, 0.0)

    private fun refusal(d: CalibrationWriteDecision) = (d as CalibrationWriteDecision.Refused).reason

    @Test fun `the write needs the capability, an explicit confirmation, a known unit and a backup`() {
        assertThat(refusal(CalibrationDeviceWrite.plan(caps(Capability.SETTINGS_BACKUP), identity, good, 1024, true, device))).isEqualTo(WriteRefusal.NOT_SUPPORTED)
        assertThat(refusal(CalibrationDeviceWrite.plan(null, identity, good, 1024, true, device))).isEqualTo(WriteRefusal.NOT_SUPPORTED)
        assertThat(refusal(CalibrationDeviceWrite.plan(caps(Capability.ENERGY_CALIBRATION_WRITE), identity, good, 1024, true, device))).isEqualTo(WriteRefusal.NOT_SUPPORTED)
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity, good, 1024, false, device))).isEqualTo(WriteRefusal.NOT_CONFIRMED)
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity.copy(serial = ""), good, 1024, true, device))).isEqualTo(WriteRefusal.UNIT_UNKNOWN)
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity, good, 1024, true, null))).isEqualTo(WriteRefusal.NO_BACKUP)
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity, good, 1024, true, emptyList()))).isEqualTo(WriteRefusal.NO_BACKUP)
    }

    @Test fun `invalid or non-increasing coefficients are refused`() {
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity, listOf(1.0, Double.NaN, 0.0), 1024, true, device))).isEqualTo(WriteRefusal.INVALID_COEFFICIENTS)
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity, listOf(1.0), 1024, true, device))).isEqualTo(WriteRefusal.INVALID_COEFFICIENTS)
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity, listOf(3000.0, -2.95), 1024, true, device))).isEqualTo(WriteRefusal.NOT_INCREASING)
        // Increasing at channel 0 but turning down before the last channel.
        assertThat(refusal(CalibrationDeviceWrite.plan(writable, identity, listOf(0.0, 3.0, -0.004), 1024, true, device))).isEqualTo(WriteRefusal.NOT_INCREASING)
    }

    @Test fun `a quadratic does not fit a linear detector but a linear fit fits a quadratic one`() {
        val linearDevice = caps(Capability.SETTINGS_BACKUP, Capability.ENERGY_CALIBRATION_WRITE, degree = 1)
        assertThat(refusal(CalibrationDeviceWrite.plan(linearDevice, identity, good, 1024, true, listOf(-5.0, 3.0)))).isEqualTo(WriteRefusal.DEGREE_UNSUPPORTED)
        val lin = CalibrationDeviceWrite.plan(linearDevice, identity, listOf(-6.0, 2.95, 0.0), 1024, true, listOf(-5.0, 3.0)) as CalibrationWriteDecision.Allowed
        assertThat(lin.coefficients).containsExactly(-6.0, 2.95).inOrder()
        val onQuad = CalibrationDeviceWrite.plan(writable, identity, listOf(-6.0, 2.95), 1024, true, device) as CalibrationWriteDecision.Allowed
        assertThat(onQuad.coefficients).containsExactly(-6.0, 2.95, 0.0).inOrder()
    }

    @Test fun `an allowed write is a confirmed, calibration-only restore of the same unit`() {
        val d = CalibrationDeviceWrite.plan(writable, identity, good, 1024, true, device, wallMs = 5) as CalibrationWriteDecision.Allowed
        val cmd = d.command
        assertThat(cmd.includeCalibration).isTrue()
        assertThat(cmd.confirmCalibration).isTrue()
        assertThat(cmd.needsConfirmation).isTrue()
        assertThat(cmd.effectiveGroups).containsExactly(SettingGroup.CALIBRATION)
        assertThat(cmd.snapshot.identity).isEqualTo(identity)
        assertThat(cmd.snapshot.values.keys).containsExactly("calibration.a0", "calibration.a1", "calibration.a2").inOrder()
        assertThat(cmd.snapshot.settings.energyCalibration).containsExactly(-6.0, 2.95, 2e-5).inOrder()
        assertThat(writable.supports(cmd)).isTrue()
        assertThat(caps(Capability.SETTINGS_BACKUP).supports(cmd)).isFalse()
    }

    @Test fun `restoring the original follows the same gates`() {
        assertThat(refusal(CalibrationDeviceWrite.planRestoreOriginal(writable, identity, null, 1024, true))).isEqualTo(WriteRefusal.NO_BACKUP)
        assertThat(refusal(CalibrationDeviceWrite.planRestoreOriginal(writable, identity, device, 1024, false))).isEqualTo(WriteRefusal.NOT_CONFIRMED)
        assertThat(refusal(CalibrationDeviceWrite.planRestoreOriginal(caps(), identity, device, 1024, true))).isEqualTo(WriteRefusal.NOT_SUPPORTED)
        val ok = CalibrationDeviceWrite.planRestoreOriginal(writable, identity, device, 1024, true) as CalibrationWriteDecision.Allowed
        assertThat(ok.coefficients).containsExactly(-5.0, 3.0, 0.0).inOrder()
        assertThat(ok.command).isInstanceOf(DetectorCommand.RestoreSettings::class.java)
    }
}
