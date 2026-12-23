package app.fieldtick.detectorinfo.screenshots

import app.fieldtick.detector.DetectorClock
import app.fieldtick.detector.DetectorCommand
import app.fieldtick.detector.DetectorDiagnostics
import app.fieldtick.detector.DetectorIdentity
import app.fieldtick.detector.DiagnosticKeys
import app.fieldtick.detector.DiagnosticSectionId
import app.fieldtick.detector.DriverEnvironment
import app.fieldtick.detector.FirmwareComponent
import app.fieldtick.detector.FirmwareTexts
import app.fieldtick.detector.evaluateFirmware
import app.fieldtick.detector.radiacode.RadiacodeModels
import app.fieldtick.detector.radiacode.SimulatorDriver
import app.fieldtick.protocol.sim.Scenarios
import app.fieldtick.protocol.sim.SimulatedRadiacode
import kotlinx.coroutines.runBlocking
import kotlin.random.Random

/** Sample diagnostics, produced by the real RadiaCode driver code against its simulator. */
object Samples {
    /** 2026-12-23 14:00 UTC (as the settings screenshots). */
    const val NOW = 1_798_034_400_000L

    private fun read(experimental: Boolean = false, firmwareMinor: Int = 15, sfr: Boolean = true): DetectorDiagnostics = runBlocking {
        val origin = System.nanoTime()
        val clock = object : DetectorClock {
            override fun elapsedMs() = (System.nanoTime() - origin) / 1_000_000
            override fun wallMs() = NOW
        }
        val driver = SimulatorDriver()
        val sim = SimulatedRadiacode(Scenarios.constant(24.0), { 1_000_000L + clock.elapsedMs() }, Random(3)).apply {
            this.firmwareMinor = firmwareMinor
            serveSfrFile = sfr
        }
        val c = driver.create(driver.newTransport(sim), DriverEnvironment(clock))
        c.handshake()
        val d = c.execute(DetectorCommand.ReadDiagnostics(experimental)).also { c.close() }
        // Fixed data-buffer statistics (a real poll count would make screenshots flaky).
        d.copy(sections = d.sections.map { s ->
            if (s.id != DiagnosticSectionId.DATA_BUFFER) s else s.copy(entries = s.entries.map { e ->
                when (e.key) {
                    DiagnosticKeys.BUF_POLLS -> e.copy(value = "1840")
                    DiagnosticKeys.BUF_RECORDS -> e.copy(value = "DoseCounter 92, Rare 92, RealTime 1838")
                    DiagnosticKeys.BUF_INCOMPLETE -> e.copy(value = "0")
                    else -> e
                }
            })
        })
    }

    /** As a real RC-110 would show it (simulator markers replaced). */
    private fun realistic(d: DetectorDiagnostics, firmware: String = "4.15", build: String = "Oct 15 2026 10:18:57"): DetectorDiagnostics {
        val id = d.identity.copy(
            vendor = "RadiaCode", serial = "RC-110-012345", simulated = false, driverId = "radiacode", storageKey = "RC-110-012345",
            firmware = listOf(FirmwareComponent(DetectorIdentity.FW_APPLICATION, firmware, build), d.identity.firmware[1]),
        )
        val sections = d.sections.map { s ->
            s.copy(entries = s.entries.filter { it.key != DiagnosticKeys.SIMULATED && it.key != DiagnosticKeys.HW_MANUFACTURER }.map { e ->
                when (e.key) {
                    DiagnosticKeys.VENDOR -> e.copy(value = "RadiaCode")
                    DiagnosticKeys.SERIAL -> e.copy(value = "RC-110-012345")
                    DiagnosticKeys.DRIVER -> e.copy(value = "radiacode")
                    DiagnosticKeys.HW_PRODUCT_NAME -> e.copy(value = "RadiaCode RC-110")
                    DiagnosticKeys.HW_FLASH_SERIAL -> e.copy(value = "RC-110-012345")
                    DiagnosticKeys.FW_ID_STRING -> e.copy(value = "RadiaCode RC-110")
                    DiagnosticKeys.FW_APPLICATION -> e.copy(value = firmware, note = build)
                    else -> e
                }
            })
        }
        val fw = d.firmware!!.let { f ->
            f.copy(
                components = id.firmware + f.components.drop(2),
                status = evaluateFirmware("RC-110", firmware, RadiacodeModels.latestKnown, RadiacodeModels.MIN_SUPPORTED,
                    listOf(RadiacodeModels.DOSE_FIX to FirmwareTexts.ADVISORY_DOSE_FIX), RadiacodeModels.CHANGELOG_URL),
            )
        }
        return d.copy(identity = id, sections = sections, firmware = fw)
    }

    val rc110: DetectorDiagnostics by lazy { realistic(read()) }
    val rc110Old: DetectorDiagnostics by lazy { realistic(read(firmwareMinor = 13), firmware = "4.13", build = "Jul 02 2025 09:41:10") }
    val simulated: DetectorDiagnostics by lazy { read(experimental = true) }
    val catalogOnly: DetectorDiagnostics by lazy { realistic(read(sfr = false)).copy(errors = listOf("RD_HW_CONFIG: no reply")) }

    fun sectionKeys(d: DetectorDiagnostics, id: DiagnosticSectionId) = d.section(id)?.entries?.map { it.key }.orEmpty()
}
