package app.fieldtick.ui.records

import app.fieldtick.R
import app.fieldtick.export.ExportSpectrum
import app.fieldtick.export.N42Writer
import app.fieldtick.export.SpectrumXmlReader
import app.fieldtick.export.SpectrumXmlWriter
import app.fieldtick.spectrum.R as SpR
import app.fieldtick.spectrum.SpectrumAnalysis
import app.fieldtick.spectrum.SpectrumExportFormat
import app.fieldtick.spectrum.SpectrumMode
import app.fieldtick.spectrum.SpectrumSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpectrumViewModelsTest : RecordsTestBase() {
    private val device = FakeSpectrumDevice()
    private var analyses = 0
    private val analyzer = SpectrumAnalyzer { s, b, sub -> analyses++; SpectrumAnalysis.analyze(s, b, sub) }

    private fun TestScope.vm(
        snapshotId: Long? = null,
        prefs: RecordsPrefs = MemoryRecordsPrefs(SpectrumPrefs(autoRefreshS = 10)),
    ) = SpectrumViewModel(snapshotId, store, device, prefs, files, app, dispatchers, analyzer, SpectrumLabels(), clock = { T0 })
        .also { track(it, it.state) }

    /** Lets already-due work run (never `advanceUntilIdle`: the refresh loop never idles). */
    private fun TestScope.settle() { runCurrent() }

    @Test fun liveRefreshBumpsVersionAndAnalysesOncePerVersion() = test {
        device.connect()
        store.addSpectrum(snapshot(name = "Garden", isBackground = true, endWallMs = T0 - 1))
        val vm = vm()
        settle()
        // Not visible yet: the detector is not polled.
        assertThat(device.reads).isEqualTo(0)
        assertThat(vm.state.value.background).isNotNull()

        vm.setVisible(true)
        settle()
        assertThat(device.reads).isEqualTo(1)
        var s = vm.state.value
        assertThat(s.live).isTrue()
        assertThat(s.mode).isEqualTo(SpectrumMode.LIVE)
        assertThat(s.snapshotWallMs).isNull()
        assertThat(s.deviceLabel).isEqualTo("RC-110 · RC-110-000123")
        assertThat(s.spectrum!!.version).isEqualTo(1)
        assertThat(s.analysis!!.basedOnVersion).isEqualTo(1)
        assertThat(s.analysis!!.hintBackgroundSubtracted).isTrue()
        assertThat(analyses).isEqualTo(1)
        assertThat(vm.analysisRuns).isEqualTo(1)

        advanceTimeBy(10_001)
        settle()
        s = vm.state.value
        assertThat(device.reads).isEqualTo(2)
        assertThat(s.spectrum!!.version).isEqualTo(2)
        assertThat(s.analysis!!.basedOnVersion).isEqualTo(2)
        assertThat(analyses).isEqualTo(2)

        // View changes that don't affect the analysis don't re-run it; subtraction does (once).
        vm.onViewChange(s.view.copy(smooth = true, showPeaks = false))
        settle()
        assertThat(analyses).isEqualTo(2)
        vm.onViewChange(vm.state.value.view.copy(subtractBackground = true))
        settle()
        assertThat(analyses).isEqualTo(3)
        assertThat(vm.state.value.analysis!!.peaksBackgroundSubtracted).isTrue()

        // Hidden: polling stops.
        vm.setVisible(false)
        advanceTimeBy(60_000)
        settle()
        assertThat(device.reads).isEqualTo(2)

        // Visible but disconnected: not live, no polling.
        device.disconnect()
        vm.setVisible(true)
        advanceTimeBy(30_000)
        settle()
        assertThat(device.reads).isEqualTo(2)
        assertThat(vm.state.value.live).isFalse()
        vm.setVisible(false)
    }

    /** Regression: the hint card collapsed on every refresh (and the screen's scroll jumped) while re-analysing. */
    @Test fun previousAnalysisStaysVisibleWhileTheNextVersionIsAnalysed() = test {
        device.connect()
        val vm = vm()
        val seen = mutableListOf<app.fieldtick.spectrum.SpectrumUiState>()
        backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { seen += it } }
        vm.setVisible(true)
        settle()
        assertThat(vm.state.value.analysis!!.basedOnVersion).isEqualTo(1)
        seen.clear()
        advanceTimeBy(10_001)
        settle()
        assertThat(vm.state.value.analysis!!.basedOnVersion).isEqualTo(2)
        assertThat(seen.filter { it.spectrum != null && it.analysis == null }).isEmpty()
        vm.setVisible(false)
    }

    @Test fun truncatedAndEmptyReadsAreHandled() = test {
        device.connect()
        val vm = vm()
        vm.setVisible(true)
        settle()
        assertThat(vm.state.value.spectrum!!.version).isEqualTo(1)
        device.next = { _, _ -> Result.success(FakeSpectrumDevice.spectrum(truncated = true)) }
        advanceTimeBy(10_001); settle()
        assertThat(vm.state.value.spectrum!!.version).isEqualTo(1) // kept the last good one
        device.next = { _, _ -> Result.success(FakeSpectrumDevice.spectrum(durationS = 0)) }
        advanceTimeBy(10_001); settle()
        assertThat(vm.state.value.spectrum).isNull() // right after a reset
        assertThat(vm.state.value.analysis).isNull()
        device.next = { _, _ -> Result.failure(IllegalStateException("link busy")) }
        advanceTimeBy(10_001); settle()
        advanceTimeBy(10_001); settle()
        // One snackbar for a run of failures, not one per poll.
        assertThat(effects.filterIsInstance<RecordsEffect.Message>().count { it.res == R.string.rec_spectrum_read_failed }).isEqualTo(1)
        vm.setVisible(false)
    }

    @Test fun sourceAndRefreshPrefsDriveTheLoop() = test {
        device.connect()
        val accumulatedFlags = mutableListOf<Boolean>()
        device.next = { acc, n -> accumulatedFlags += acc; Result.success(FakeSpectrumDevice.spectrum(durationS = 10L * n)) }
        val prefs = MemoryRecordsPrefs(SpectrumPrefs(autoRefreshS = 0))
        val vm = vm(prefs = prefs)
        vm.setVisible(true)
        settle()
        advanceTimeBy(60_000); settle()
        assertThat(device.reads).isEqualTo(1) // paused: one read on entry only
        vm.onSourceChange(SpectrumSource.SINCE_RESET)
        settle()
        assertThat(accumulatedFlags).containsExactly(true, false).inOrder()
        assertThat(vm.state.value.source).isEqualTo(SpectrumSource.SINCE_RESET)
        vm.onAutoRefreshChange(5)
        settle()
        advanceTimeBy(5_001); settle()
        assertThat(device.reads).isEqualTo(4)
        vm.setVisible(false)
    }

    @Test fun resetAndSaveSnapshot() = test {
        device.connect()
        val vm = vm()
        vm.setVisible(true)
        settle()
        // Accumulated view: the engine command reads and stores the accumulated spectrum (default name when blank).
        vm.onSaveSnapshot("  ", markAsBackground = false)
        settle()
        assertThat(device.saved.single().first).startsWith("Spectrum ")
        assertThat(device.saved.single().second).isFalse()
        assertThat(device.savedAccumulated).containsExactly(true)
        assertThat(store.spectra.value).isEmpty() // nothing written past the engine
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_spectrum_saved)
        device.saved.clear()
        device.savedAccumulated.clear()

        vm.onSourceChange(SpectrumSource.SINCE_RESET)
        settle()
        vm.onSaveSnapshot("Garden bg", markAsBackground = true)
        settle()
        assertThat(device.saved).containsExactly("Garden bg" to true)
        assertThat(device.savedAccumulated).containsExactly(false)
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_spectrum_saved_background)

        vm.onResetSpectrum()
        settle()
        assertThat(device.resets).isEqualTo(1)
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_spectrum_reset_done)
        assertThat(vm.state.value.busy).isFalse()
        vm.setVisible(false)
    }

    @Test fun snapshotViewUsesBackgroundExceptForTheBackgroundItself() = test {
        val bg = store.addSpectrum(snapshot(name = "Garden", isBackground = true, endWallMs = T0))
        val rock = store.addSpectrum(snapshot(name = "Monazite", scale = 4, endWallMs = T0 + 600_000))
        val vmRock = vm(snapshotId = rock)
        settle()
        val s = vmRock.state.value
        assertThat(s.live).isFalse()
        assertThat(s.mode).isEqualTo(SpectrumMode.SNAPSHOT)
        assertThat(s.snapshotWallMs).isEqualTo(T0 + 600_000)
        assertThat(s.snapshotName).isEqualTo("Monazite")
        assertThat(s.spectrum!!.label).isEqualTo("Monazite")
        assertThat(s.background!!.id).isEqualTo("bg-$bg")
        assertThat(s.analysis).isNotNull()
        assertThat(device.reads).isEqualTo(0)
        vmRock.onResetSpectrum()
        vmRock.onSaveSnapshot("x", false)
        settle()
        assertThat(device.resets).isEqualTo(0)
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_spectrum_live_only)

        val vmBg = vm(snapshotId = bg)
        settle()
        assertThat(vmBg.state.value.spectrum).isNotNull()
        assertThat(vmBg.state.value.background).isNull()
    }

    @Test fun unnamedSnapshotIsTitledWithItsDefaultName() = test {
        val id = store.addSpectrum(snapshot(name = "", endWallMs = T0))
        val vm = SpectrumViewModel(
            id, store, device, MemoryRecordsPrefs(), files, app, dispatchers, analyzer,
            SpectrumLabels(snapshotPrefix = "Spektrum", locale = java.util.Locale.forLanguageTag("cs"), datePattern = "d. M. HH:mm"),
            zone = java.time.ZoneOffset.UTC, clock = { T0 },
        ).also { track(it, it.state) }
        settle()
        // Numeric in Czech ("23. 12. 15:49"), never a month abbreviation like "pro".
        val expected = "Spektrum " + java.time.format.DateTimeFormatter.ofPattern("d. M. HH:mm").format(java.time.Instant.ofEpochMilli(T0).atZone(java.time.ZoneOffset.UTC))
        assertThat(vm.state.value.snapshotName).isEqualTo(expected)
        assertThat(vm.state.value.snapshotName).matches("Spektrum \\d{1,2}\\. \\d{1,2}\\. \\d{2}:\\d{2}")
    }

    @Test fun exportsParseBack() = test {
        store.addSpectrum(snapshot(name = "Garden", isBackground = true, endWallMs = T0))
        val sid = store.addSession(session())
        val rock = store.addSpectrum(snapshot(name = "Monazite", scale = 4, endWallMs = T0 + 600_000).copy(sessionId = sid))
        val vm = vm(snapshotId = rock)
        settle()

        vm.onExport(SpectrumExportFormat.RADIACODE_XML)
        settle()
        val xmlFile = lastEffect<RecordsEffect.SaveFile>().file
        val parsed = SpectrumXmlReader.read(xmlFile.inputStream())
        assertThat(parsed.counts).isEqualTo(FakeSpectrumDevice.counts(4))
        assertThat(parsed.serial).isEqualTo("RC-110-000123")
        assertThat(parsed.background).isNotNull()

        vm.onExport(SpectrumExportFormat.N42)
        settle()
        val n42Save = lastEffect<RecordsEffect.SaveFile>()
        // SAF providers append ".xml" to an application/xml document: "Save to…" declares N42 as octet-stream.
        assertThat(n42Save.mime).isEqualTo("application/octet-stream")
        assertThat(n42Save.file.name).endsWith(".n42")
        val n42 = xml(n42Save.file)
        assertThat(n42.documentElement.localName).isEqualTo("RadInstrumentData")
        // The firmware of the session the snapshot was taken in, not "unknown".
        assertThat(n42.getElementsByTagNameNS("*", "RadInstrumentComponentVersion").item(0).textContent).isEqualTo("4.15")
        assertThat(n42.getElementsByTagNameNS("*", "ChannelData").length).isAtLeast(1)

        vm.onExport(SpectrumExportFormat.CSV)
        settle()
        val rows = lastEffect<RecordsEffect.SaveFile>().file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertThat(rows.first()).isEqualTo("channel,energy_center_kev,counts,background_counts")
        assertThat(rows).hasSize(1025)
        assertThat(rows[241].split(',')[2].toLong()).isEqualTo(FakeSpectrumDevice.counts(4)[240])

        vm.onShare()
        settle()
        assertThat(lastEffect<RecordsEffect.ShareFile>().mime).isEqualTo("text/xml")
        assertThat(vm.state.value.busy).isFalse()
    }

    @Test fun listCompareBackgroundRenameDelete() = test {
        val a = store.addSpectrum(snapshot(name = "Garden", isBackground = true, endWallMs = T0))
        val b = store.addSpectrum(snapshot(name = "", endWallMs = T0 + 1_000))
        val prefs = MemoryRecordsPrefs()
        val list = SpectrumListViewModel(store, prefs, files, app, dispatchers, SpectrumLabels(), java.time.ZoneOffset.UTC)
            .also { track(it, it.state) }
        settle()
        var items = list.state.value.items
        assertThat(items.map { it.id }).containsExactly(b.toString(), a.toString()).inOrder()
        assertThat(items.first().name).startsWith("Spectrum ")
        assertThat(items.first { it.id == a.toString() }.isBackground).isTrue()
        assertThat(items.first().hint).isNotNull()

        list.onToggleCompare(b.toString())
        settle()
        assertThat(prefs.spectrum.value.compareId).isEqualTo(b)
        assertThat(list.state.value.items.first { it.id == b.toString() }.isCompared).isTrue()

        // The live/snapshot screen shows the compare overlay picked in the list.
        val live = vm(prefs = prefs)
        settle()
        assertThat(live.state.value.compare!!.id).isEqualTo("cmp-$b")
        live.onClearCompare()
        settle()
        assertThat(prefs.spectrum.value.compareId).isNull()
        list.onToggleCompare(b.toString())

        list.onSetBackground(b.toString())
        list.onRename(a.toString(), " Old garden ")
        settle()
        items = list.state.value.items
        assertThat(items.first { it.id == b.toString() }.isBackground).isTrue()
        assertThat(items.first { it.id == a.toString() }.isBackground).isFalse()
        assertThat(items.first { it.id == a.toString() }.name).isEqualTo("Old garden")

        list.onExport(a.toString(), SpectrumExportFormat.N42)
        settle()
        assertThat(lastEffect<RecordsEffect.SaveFile>().file.name).endsWith(".n42")

        list.onDelete(b.toString())
        settle()
        assertThat(store.spectra.value).doesNotContainKey(b)
        assertThat(prefs.spectrum.value.compareId).isNull()
    }

    // ---- Saved-spectra import ---------------------------------------------------------------------

    private fun TestScope.listVm(zone: java.time.ZoneId = java.time.ZoneOffset.UTC) =
        SpectrumListViewModel(store, MemoryRecordsPrefs(), files, app, dispatchers, SpectrumLabels(), zone)
            .also { track(it, it.state) }

    private fun importedSample(name: String = "Imported sample") = ExportSpectrum(
        counts = longArrayOf(10, 20, 30), a0 = 0.0, a1 = 2.5, a2 = 0.0,
        realTimeS = 60.0, liveTimeS = 59.0, startWallMs = T0 - 60_000, endWallMs = T0,
        serial = "RC-110-000123", model = "RadiaCode-110", name = name,
    )

    @Test fun listImportsRadiaCodeXmlAndSkipsDuplicates() = test {
        val list = listVm()
        settle()
        val xml = SpectrumXmlWriter.toString(importedSample())
        list.onSpectrumFilePicked("sample.xml") { xml.byteInputStream() }
        settle()

        val saved = store.spectra.value.values.single()
        assertThat(saved.name).isEqualTo("Imported sample")
        assertThat(saved.counts.toList()).containsExactly(10L, 20L, 30L).inOrder()
        assertThat(saved.deviceSerial).isEqualTo("RC-110-000123")
        assertThat(saved.deviceKey).isEqualTo("RC-110-000123")
        assertThat(saved.deviceDriver).isEqualTo("radiacode")
        assertThat(saved.note).contains("sample.xml")
        assertThat(saved.isBackground).isFalse()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(SpR.string.sp_import_done)
        assertThat(list.state.value.items).hasSize(1)

        // The same measurement again is a duplicate: nothing new is stored, the user is told.
        list.onSpectrumFilePicked("sample-again.xml") { xml.byteInputStream() }
        settle()
        assertThat(store.spectra.value).hasSize(1)
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(SpR.string.sp_import_duplicates)
    }

    @Test fun listImportsRadiaCodeXmlWithNestedBackground() = test {
        val list = listVm()
        settle()
        val bg = importedSample("Background").copy(counts = longArrayOf(1, 2))
        val xml = SpectrumXmlWriter.toString(importedSample().copy(background = bg))
        list.onSpectrumFilePicked("with-bg.xml") { xml.byteInputStream() }
        settle()

        val values = store.spectra.value.values
        assertThat(values).hasSize(2)
        assertThat(values.count { it.isBackground }).isEqualTo(1)
        assertThat(values.first { it.isBackground }.counts.toList()).containsExactly(1L, 2L).inOrder()
    }

    @Test fun listImportsN42Measurements() = test {
        val list = listVm()
        settle()
        val bg = importedSample("Background").copy(counts = longArrayOf(1, 2))
        val n42 = N42Writer.toString(importedSample().copy(background = bg))
        list.onSpectrumFilePicked("sample.n42") { n42.byteInputStream() }
        settle()

        val values = store.spectra.value.values
        assertThat(values).hasSize(2)
        assertThat(values.count { it.isBackground }).isEqualTo(1)
        // An N42 export names its instrument by serial/metadata, not by a RadiaCode XML label.
        assertThat(values.first { !it.isBackground }.deviceDriver).isEqualTo("radiacode")
    }

    @Test fun listImportRejectsUnsupportedAndUnreadableFiles() = test {
        val list = listVm()
        settle()
        list.onSpectrumFilePicked("notes.html") { "<html><body>hi</body></html>".byteInputStream() }
        settle()
        assertThat(store.spectra.value).isEmpty()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(SpR.string.sp_import_unsupported)

        list.onSpectrumFilePicked("gone.xml") { null }
        settle()
        assertThat(store.spectra.value).isEmpty()
        // A provider that refuses the document gets its own localised message (no English exception text).
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(SpR.string.sp_import_unreadable)
    }
}
