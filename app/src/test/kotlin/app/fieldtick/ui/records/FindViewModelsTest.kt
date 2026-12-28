package app.fieldtick.ui.records

import app.fieldtick.data.db.FindVisibility
import app.fieldtick.data.db.visibility
import android.graphics.Bitmap
import app.fieldtick.R
import app.fieldtick.data.db.RockMeasurement
import app.fieldtick.export.CoordinateBlur
import app.fieldtick.export.FindCard
import app.fieldtick.model.AlarmLevel
import app.fieldtick.sessions.card.FindCardFormat
import app.fieldtick.sessions.card.FindCardRequest
import app.fieldtick.sessions.card.FindCardStyle
import app.fieldtick.sessions.model.BulkShareChoice
import app.fieldtick.sessions.model.BulkSharePrompt
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.FindExportFormat
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.PhotoRef
import app.fieldtick.sessions.model.RockOrder
import app.fieldtick.sessions.model.RocksView
import app.fieldtick.sessions.model.CatalogueSort
import app.fieldtick.sessions.model.CatalogueFilter
import app.fieldtick.sessions.model.CatalogueControls
import app.fieldtick.sessions.model.CatalogueChain
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class FindViewModelsTest : RecordsTestBase() {
    private var renders = 0

    private fun TestScope.detail(id: Long) = FindDetailViewModel(
        id, store, files, app, dispatchers, ZoneOffset.UTC,
        renderCard = { renders++; Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888) },
        hintText = { "hint:${it.hint}" },
    )

    private fun rock(findId: Long?, score: Double, settled: Boolean = true, wallMs: Long = T0) = RockMeasurement(
        findId = findId, wallMs = wallMs, durationS = 120.0, netCps = score * 77, netCpsSigma = 3.0, grossCps = score * 77 + 15,
        backgroundCps = 15.0, ratio = (score * 77 + 15) / 15, contactMicroSvH = score + 0.13, peakCps = score * 90,
        deviceSerial = "RC-103-000555", deviceModel = "RadiaCode-103", cpsPerMicroSvH = 30.0, settled = settled, score = score,
    )

    @Test fun detailMapsFindRockSpectrumAndSession() = test {
        val sid = store.addSession(session(), walk())
        val fid = store.addFind(find(sid))
        val primary = store.addRock(rock(fid, 2.5, wallMs = T0 + 2))
        store.addRock(rock(fid, 1.0, wallMs = T0 + 1).copy(id = 0)).also { store.finds.value[fid]!!.let { f -> store.finds.value = store.finds.value + (fid to f.copy(rockMeasurementId = primary)) } }
        store.addSpectrum(snapshot(name = "bg", isBackground = true, endWallMs = T0))
        val spId = store.addSpectrum(snapshot(name = "rock", scale = 3, endWallMs = T0 + 30_000).copy(findId = fid))
        store.finds.value = store.finds.value + (fid to store.finds.value[fid]!!.copy(spectrumId = spId))

        val vm = track(detail(fid)).also { track(it, it.state, it.mapFind) }
        advanceUntilIdle()
        val s = vm.state.value
        val f = s.find!!
        assertThat(f.name).isEqualTo("Uraninite?")
        assertThat(f.sessionName).isEqualTo("Svornost dump")
        assertThat(f.rock!!.id).isEqualTo(primary)
        // Contract: RockMeasurement.score is the net µSv/h (what the engine stores) and the UI shows it as such.
        assertThat(f.rock!!.netMicroSvH).isEqualTo(2.5)
        assertThat(f.headlineDoseRate).isEqualTo(f.peakDoseRate)
        assertThat(f.headlineRatio).isEqualTo(f.ratio)
        assertThat(f.deviceModel).isEqualTo("RC-103")
        assertThat(s.otherRocks.map { it.netMicroSvH }).containsExactly(1.0)
        assertThat(s.spectrum!!.spectrumId).isEqualTo(spId)
        assertThat(s.spectrum!!.hint).startsWith("hint:")
        assertThat(vm.mapFind.value!!.id).isEqualTo(fid.toString())
        assertThat(s.loading).isFalse()
    }

    @Test fun pickedAndCapturedPhotosAreStoredAndRemoved() = test {
        val fid = store.addFind(find(null))
        val vm = track(detail(fid)).also { track(it, it.state) }
        advanceUntilIdle()

        val bytes = ByteArray(2048) { it.toByte() }
        vm.onPhotoPicked("image/png") { ByteArrayInputStream(bytes) }
        advanceUntilIdle()
        val name = store.finds.value[fid]!!.photoPaths.single()
        assertThat(name).endsWith(".png")
        val file = files.photoFile(name)
        assertThat(file.readBytes()).isEqualTo(bytes)
        assertThat(vm.state.value.find!!.photos.single().path).isEqualTo(file.absolutePath)

        // Camera: success attaches, cancel deletes the reserved file.
        val shot = files.newPhotoFile("find").apply { writeBytes(bytes) }
        vm.onPhotoCaptured(shot, success = true)
        val cancelled = files.newPhotoFile("find").apply { writeBytes(ByteArray(0)) }
        vm.onPhotoCaptured(cancelled, success = false)
        advanceUntilIdle()
        assertThat(store.finds.value[fid]!!.photoPaths).containsExactly(name, shot.name).inOrder()
        assertThat(cancelled.exists()).isFalse()

        vm.onRemovePhoto(PhotoRef(file.absolutePath))
        advanceUntilIdle()
        assertThat(file.exists()).isFalse()
        assertThat(store.finds.value[fid]!!.photoPaths).containsExactly(shot.name)

        // An unreadable pick reports an error and leaves no stray file.
        val before = files.photosDir.listFiles()!!.size
        vm.onPhotoPicked("image/jpeg") { null }
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.Message>().res).isEqualTo(R.string.rec_error_photo)
        assertThat(files.photosDir.listFiles()!!.size).isEqualTo(before)
    }

    @Test fun exportsAreBlurredAndValid() = test {
        val fid = store.addFind(find(null))
        val vm = track(detail(fid)).also { track(it, it.state) }
        advanceUntilIdle()
        val f = store.finds.value[fid]!!
        val b = CoordinateBlur.blur(f.lat!!, f.lon!!, 1000)

        vm.onExport(FindExportFormat.GPX, ExportTarget.SHARE, blurMeters = 1000)
        advanceUntilIdle()
        val gpx = lastEffect<RecordsEffect.ShareFile>()
        assertThat(gpx.mime).isEqualTo(FindExportFormat.GPX.mime)
        val wpt = xml(gpx.file).getElementsByTagNameNS("*", "wpt").item(0) as Element
        assertThat(wpt.getAttribute("lat").toDouble()).isWithin(1e-7).of(b.lat)
        assertThat(wpt.getAttribute("lon").toDouble()).isWithin(1e-7).of(b.lon)
        assertThat(gpx.file.readText()).doesNotContain(String.format(java.util.Locale.ROOT, "%.5f", f.lat!!))
        assertThat(gpx.file.readText()).doesNotContain("on the dump") // the note may describe the spot
        assertThat(store.finds.value[fid]!!.sharedAt).isNotNull()

        vm.onExport(FindExportFormat.KML, ExportTarget.SAVE, blurMeters = 1000)
        advanceUntilIdle()
        val kml = lastEffect<RecordsEffect.SaveFile>()
        val coords = xml(kml.file).getElementsByTagNameNS("*", "coordinates").item(0).textContent.trim().split(',')
        assertThat(coords[0].toDouble()).isWithin(1e-7).of(b.lon)
        assertThat(coords[1].toDouble()).isWithin(1e-7).of(b.lat)

        // Exact export for the user's own use.
        vm.onExport(FindExportFormat.GPX, ExportTarget.SAVE, blurMeters = 0)
        advanceUntilIdle()
        val exact = xml(lastEffect<RecordsEffect.SaveFile>().file).getElementsByTagNameNS("*", "wpt").item(0) as Element
        assertThat(exact.getAttribute("lat").toDouble()).isWithin(1e-7).of(f.lat!!)

        // A share is a publish: "exact" without the per-share confirmation is rounded to 100 m…
        vm.onExport(FindExportFormat.GPX, ExportTarget.SHARE, blurMeters = 0)
        advanceUntilIdle()
        val clampedFile = lastEffect<RecordsEffect.ShareFile>().file
        val clamped = xml(clampedFile).getElementsByTagNameNS("*", "wpt").item(0) as Element
        assertThat(clamped.getAttribute("lat").toDouble()).isWithin(1e-7).of(CoordinateBlur.blur(f.lat!!, f.lon!!, 100).lat)
        assertThat(clampedFile.readText()).doesNotContain(String.format(java.util.Locale.ROOT, "%.5f", f.lat!!))
        // …and exact only when confirmed — still without the note or the detector serial.
        vm.onExport(FindExportFormat.KML, ExportTarget.SHARE, blurMeters = 0, exactConfirmed = true)
        advanceUntilIdle()
        val confirmed = lastEffect<RecordsEffect.ShareFile>().file.readText()
        assertThat(confirmed).contains(String.format(java.util.Locale.ROOT, "%.5f", f.lat!!).dropLast(1))
        assertThat(confirmed).doesNotContain("on the dump")
        assertThat(confirmed).doesNotContain("RC-110-000123")
    }

    @Test fun shareCardRendersOffMainWritesPngAndMarksShared() = test {
        val fid = store.addFind(find(null))
        val vm = track(detail(fid)).also { track(it, it.state) }
        advanceUntilIdle()
        val card = FindCard("Uraninite?", "11.7", "µSv/h", "×90", null, "RC-110", "2025-12-22", null, AlarmLevel.WARNING, "FieldTick")
        vm.onShareCard(FindCardRequest(fid, null, FindCardFormat.entries.first(), card, FindCardStyle(), includesPlace = false))
        advanceUntilIdle()
        val share = lastEffect<RecordsEffect.ShareFile>()
        assertThat(renders).isEqualTo(1)
        assertThat(share.mime).isEqualTo("image/png")
        assertThat(share.file.name).endsWith(".png")
        assertThat(share.file.length()).isGreaterThan(0L)
        assertThat(store.finds.value[fid]!!.sharedAt).isNotNull()
    }

    @Test fun visibilityLevelsAreAppliedToOneFindAndToASelection() = test {
        val a = store.addFind(find(null)); val b = store.addFind(find(null))
        val vm = track(detail(a)).also { track(it, it.state) }
        vm.onSetVisibility(FindVisibility.GROUP)
        advanceUntilIdle()
        assertThat(vm.state.value.find!!.visibility).isEqualTo(FindVisibility.GROUP)
        assertThat(vm.state.value.find!!.isPrivate).isTrue()
        vm.onSetVisibility(FindVisibility.PUBLIC)
        advanceUntilIdle()
        assertThat(vm.state.value.find!!.isPrivate).isFalse()
        store.setFindVisibility(listOf(a, b), FindVisibility.PRIVATE)
        assertThat(store.finds.value[b]!!.isPrivate).isTrue()
        assertThat(store.finds.value[a]!!.shareWithGroup).isFalse()
    }

    @Test fun aBulkShareOfOlderFindsDuringAnOutingAsksFirst() = test {
        val old1 = store.addFind(find(null, "old 1")); val old2 = store.addFind(find(null, "old 2")); val new = store.addFind(find(null, "new"))
        store.olderThanOuting = setOf(old1, old2)
        val vm = track(FindsViewModel(store, files, MemoryRecordsPrefs(), app, dispatchers)).also { track(it, it.state) }
        advanceUntilIdle()
        // Cancel: nothing changes
        vm.onSetVisibility(listOf(old1, old2, new), FindVisibility.GROUP)
        advanceUntilIdle()
        assertThat(vm.state.value.bulkShare).isEqualTo(BulkSharePrompt(olderCount = 2, total = 3))
        assertThat(store.finds.value[new]!!.visibility).isEqualTo(FindVisibility.PRIVATE)
        vm.onBulkShareChoice(BulkShareChoice.CANCEL)
        advanceUntilIdle()
        assertThat(vm.state.value.bulkShare).isNull()
        assertThat(store.explicitShares).isEmpty()
        assertThat(store.finds.value.values.map { it.visibility }.toSet()).containsExactly(FindVisibility.PRIVATE)
        // Only new: every level changes, only the find of the outing is shared as a choice
        vm.onSetVisibility(listOf(old1, old2, new), FindVisibility.GROUP)
        advanceUntilIdle()
        vm.onBulkShareChoice(BulkShareChoice.ONLY_NEW)
        advanceUntilIdle()
        assertThat(store.explicitShares.single()).containsExactly(new)
        assertThat(listOf(old1, old2, new).map { store.finds.value[it]!!.visibility }.toSet()).containsExactly(FindVisibility.GROUP)
        // Share: all of them
        store.explicitShares.clear()
        vm.onSetVisibility(listOf(old1, old2, new), FindVisibility.PUBLIC)
        advanceUntilIdle()
        vm.onBulkShareChoice(BulkShareChoice.SHARE_ALL)
        advanceUntilIdle()
        assertThat(store.explicitShares.single()).containsExactly(old1, old2, new)
        // no prompt: a single find, Private, or nothing from before the outing
        store.explicitShares.clear()
        vm.onSetVisibility(listOf(old1), FindVisibility.GROUP)
        vm.onSetVisibility(listOf(old1, old2), FindVisibility.PRIVATE)
        store.olderThanOuting = emptySet()
        vm.onSetVisibility(listOf(old1, new), FindVisibility.GROUP)
        advanceUntilIdle()
        assertThat(vm.state.value.bulkShare).isNull()
        assertThat(store.explicitShares).hasSize(3)
    }

    @Test fun editsPrivacyBlurAndDelete() = test {
        val fid = store.addFind(find(null).copy(photoPaths = listOf(files.newPhotoFile().apply { writeText("x") }.name)))
        val photo = files.photoFile(store.finds.value[fid]!!.photoPaths.single())
        val vm = track(detail(fid)).also { track(it, it.state) }
        vm.onRename(" Torbernite ", " crust ")
        vm.onSetPrivate(false)
        vm.onBlurChange(100)
        advanceUntilIdle()
        val s = vm.state.value
        assertThat(s.find!!.name).isEqualTo("Torbernite")
        assertThat(s.find!!.note).isEqualTo("crust")
        assertThat(s.find!!.isPrivate).isFalse()
        assertThat(s.blurMeters).isEqualTo(100)
        assertThat(store.settingsFlow.value.sharing.blurMeters).isEqualTo(100)

        vm.onOpenUrl("https://mapa.zhavamista.cz/")
        advanceUntilIdle()
        assertThat(lastEffect<RecordsEffect.OpenUrl>().url).isEqualTo("https://mapa.zhavamista.cz/")

        vm.onDelete()
        advanceUntilIdle()
        assertThat(effects.last()).isEqualTo(RecordsEffect.Back)
        assertThat(store.finds.value).isEmpty()
        assertThat(photo.exists()).isFalse()
    }

    @Test fun leaderboardMapsAndPersistsOrder() = test {
        val sid = store.addSession(session())
        val a = store.addFind(find(sid, "A").copy(peakDoseRate = 1.0, wallMs = T0 + 1))
        val b = store.addFind(find(null, "B").copy(peakDoseRate = 5.0, wallMs = T0 + 2, ratio = null))
        store.addRock(rock(b, 3.0))
        val prefs = MemoryRecordsPrefs()
        val vm = track(FindsViewModel(store, files, prefs, app, dispatchers)).also { track(it, it.state) }
        advanceUntilIdle()
        assertThat(vm.state.value.finds.map { it.name }).containsExactly("B", "A").inOrder()
        assertThat(vm.state.value.finds.first { it.id == a }.deviceModel).isEqualTo("RC-110") // from the session
        assertThat(vm.state.value.finds.first { it.id == b }.rock!!.netMicroSvH).isEqualTo(3.0)
        vm.onOrderChange(FindOrder.PEAK_DOSE)
        advanceUntilIdle()
        assertThat(prefs.findOrder.value).isEqualTo(FindOrder.PEAK_DOSE)
        assertThat(vm.state.value.order).isEqualTo(FindOrder.PEAK_DOSE)
    }

    @Test fun leaderboardResolvesSessionOutsideSummaryProjection() = test {
        val sid = store.addSession(session())
        val fid = store.addFind(find(sid))
        val staleProjection = object : RecordsStore by store {
            override fun observeSessions() = kotlinx.coroutines.flow.flowOf(emptyList<app.fieldtick.data.db.SessionSummary>())
        }
        val vm = track(FindsViewModel(staleProjection, files, MemoryRecordsPrefs(), app, dispatchers)).also { track(it, it.state) }
        advanceUntilIdle()
        val mapped = vm.state.value.finds.single { it.id == fid }
        assertThat(mapped.deviceModel).isEqualTo("RC-110")
        assertThat(mapped.sessionName).isEqualTo("Svornost dump")
    }

    @Test fun rockWithoutBackgroundShowsGrossNotZero() = test {
        val f = store.addFind(find(null))
        // What the engine stores when no background is known.
        store.addRock(rock(f, 0.0).copy(backgroundCps = 0.0, ratio = 0.0, netCps = 310.0, grossCps = 310.0, contactMicroSvH = 4.2, backgroundKnown = false))
        val vm = track(detail(f)).also { track(it, it.state) }
        advanceUntilIdle()
        val r = vm.state.value.find!!.rock!!
        assertThat(r.backgroundKnown).isFalse()
        assertThat(r.netMicroSvH).isEqualTo(4.2)
    }

    @Test fun rockRankingMapsFindsAndFiltersSettled() = test {
        val f1 = store.addFind(find(null, "Pitchblende").copy(photoPaths = listOf("p1.jpg")))
        store.addRock(rock(f1, 4.0))
        store.addRock(rock(null, 1.0, settled = false))
        val prefs = MemoryRecordsPrefs()
        val vm = track(RockRankingViewModel(store, files, prefs, app, dispatchers)).also { track(it, it.state) }
        advanceUntilIdle()
        val s = vm.state.value
        assertThat(s.rocks).hasSize(2)
        val top = s.rocks.first()
        assertThat(top.findName).isEqualTo("Pitchblende")
        assertThat(top.findPhoto!!.path).isEqualTo(File(files.photosDir, "p1.jpg").absolutePath)
        assertThat(top.netMicroSvH).isEqualTo(4.0)
        vm.onOnlySettledChange(true)
        vm.onOrderChange(RockOrder.NEWEST)
        advanceUntilIdle()
        assertThat(vm.state.value.rocks).hasSize(1)
        assertThat(prefs.rockOrder.value).isEqualTo(RockOrder.NEWEST to true)
    }

    @Test fun theCatalogueViewAndControlsSurviveProcessDeath() = test {
        val saved = androidx.lifecycle.SavedStateHandle()
        val vm = track(RockRankingViewModel(store, files, MemoryRecordsPrefs(), app, dispatchers, saved)).also { track(it, it.state) }
        vm.onViewChange(RocksView.CATALOGUE)
        vm.onCatalogueControls(
            CatalogueControls(
                filter = CatalogueFilter(query = "uran", chains = setOf(CatalogueChain.URANIUM), withPhotoOnly = true),
                sort = CatalogueSort.NAME,
            ),
        )
        advanceUntilIdle()
        val reborn = track(RockRankingViewModel(store, files, MemoryRecordsPrefs(), app, dispatchers, saved)).also { track(it, it.state) }
        advanceUntilIdle()
        assertThat(reborn.state.value.view).isEqualTo(RocksView.CATALOGUE)
        val c = reborn.state.value.catalogue.controls
        assertThat(c.sort).isEqualTo(CatalogueSort.NAME)
        assertThat(c.filter.query).isEqualTo("uran")
        assertThat(c.filter.withPhotoOnly).isTrue()
        assertThat(c.filter.chains).containsExactly(CatalogueChain.URANIUM)
    }
}
