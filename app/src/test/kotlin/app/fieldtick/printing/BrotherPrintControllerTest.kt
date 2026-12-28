package app.fieldtick.printing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.fieldtick.brother.BitImage
import app.fieldtick.brother.BrotherError
import app.fieldtick.brother.BrotherException
import app.fieldtick.brother.BrotherFailure
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import app.fieldtick.brother.PermissionKind
import app.fieldtick.prefs.UiPrefsStore
import app.fieldtick.qr.label.LabelContent
import app.fieldtick.sessions.model.BrotherJobUi
import app.fieldtick.sessions.model.PrinterReadiness
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Whole print batches against scripted (fake) printers: no socket, no Bluetooth, no real device. */
@RunWith(RobolectricTestRunner::class)
class BrotherPrintControllerTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val model = BrotherModel.QL_820NWB
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    /** One job per label (the chain default is covered by its own test). */
    private val one = app.fieldtick.sessions.model.BrotherBatchOptions(chain = false)

    private class Env(
        val controller: BrotherPrintController,
        val store: BrotherPrinterStore,
        val links: MutableList<ScriptedLink>,
        val rasterized: MutableList<String>,
        val printer: BrotherPrinter,
    ) {
        /** Jobs that were actually sent (a write that ends with Control-Z). */
        fun sentJobs() = links.flatMap { it.writes }.filter { it.isNotEmpty() && it.last().toInt() == 0x1A }
    }

    /** Behaviour of the fake printer, changeable between steps. */
    private class Behaviour {
        var loadedWidth = 62
        var e2 = 0
        var answersStatus = true
        var completes = true
        var openFails: BrotherException? = null
    }

    private fun env(b: Behaviour, link: LinkKind = LinkKind.WIFI_TCP, permissions: Boolean = true, pauseMs: Long = 0, dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Unconfined): Env {
        val prefs = ctx.getSharedPreferences("ctl_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = BrotherPrinterStore(prefs)
        val printer = store.add(BrotherPrinter("", "Lab QL", model, link, host = "192.0.2.50", btAddress = "02:00:5E:00:00:01"))
        val links = ArrayList<ScriptedLink>()
        val rasterized = ArrayList<String>()
        val brotherLinks = BrotherLinks(ctx, localNetworkGranted = { permissions }, bluetoothConnectGranted = { permissions })
        val uiPrefs = UiPrefsStore.create(ctx, scope, "ui_ctl_${System.nanoTime()}")
        val controller = BrotherPrintController(
            store, brotherLinks, uiPrefs, if (dispatcher === Dispatchers.Unconfined) scope else CoroutineScope(SupervisorJob() + dispatcher), io = dispatcher,
            rasterize = { m, media, label, _ ->
                rasterized += "${media.id}:${label.labelId}"
                BitImage.blank(media.geometryFor(m).printPins, 150)
            },
            openLink = {
                b.openFails?.let { throw it }
                ScriptedLink { w, self ->
                    when {
                        w.size == 3 && w[2].toInt() == 'S'.code -> if (b.answersStatus) self.reply(qlStatus(model, widthMm = b.loadedWidth, e2 = b.e2)) else Unit
                        w.isNotEmpty() && w.last().toInt() == 0x1A -> if (b.completes) self.reply(qlStatus(model, widthMm = b.loadedWidth, statusType = 0x01))
                    }
                }.also { links += it }
            },
            unconfirmedPauseMs = pauseMs,
        )
        return Env(controller, store, links, rasterized, printer)
    }

    private fun labels(n: Int) = List(n) { LabelContent("0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f%02x".format(it), "Find $it", "", "") }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun aDoubleTapAndADoubleRetryStartOnlyOneBatch() {
        val d = kotlinx.coroutines.test.StandardTestDispatcher()
        val b = Behaviour()
        val e = env(b, dispatcher = d)
        e.controller.print(e.printer.id, "ql-c62", labels(2), one)
        // The job is "running" at once, before the worker has had a single turn: a second tap is refused.
        assertThat(e.controller.job.value).isInstanceOf(BrotherJobUi.Running::class.java)
        e.controller.print(e.printer.id, "ql-c62", labels(2), one)
        d.scheduler.advanceUntilIdle()
        assertThat(e.controller.job.value).isInstanceOf(BrotherJobUi.Finished::class.java)
        assertThat(e.sentJobs()).hasSize(2)
        assertThat(e.links).hasSize(2)

        // Same after a failure: two quick "Try again" taps resume once.
        e.controller.clearJob()
        b.e2 = 0x10
        e.controller.print(e.printer.id, "ql-c62", labels(3), one)
        d.scheduler.advanceUntilIdle()
        assertThat(e.controller.job.value).isInstanceOf(BrotherJobUi.Failed::class.java)
        b.e2 = 0
        e.controller.resume()
        e.controller.resume()
        e.controller.skipFailed() // also refused while running
        d.scheduler.advanceUntilIdle()
        assertThat(e.controller.job.value).isInstanceOf(BrotherJobUi.Finished::class.java)
        assertThat(e.sentJobs()).hasSize(2 + 3)
    }

    private fun indexes(job: ByteArray, vararg pat: Int): List<Int> {
        val out = ArrayList<Int>()
        outer@ for (i in 0..job.size - pat.size) { for (j in pat.indices) if (job[i + j].toInt() != pat[j]) continue@outer; out += i }
        return out
    }

    @Test fun chainModeSendsOneJobPerChunkWithTheChosenCutMode() {
        val b = Behaviour()
        val e = env(b)
        e.controller.print(e.printer.id, "ql-c62", labels(12), app.fieldtick.sessions.model.BrotherBatchOptions(chain = true, cutAtEndOnly = false))
        assertThat(e.controller.job.value).isInstanceOf(BrotherJobUi.Finished::class.java)
        val jobs = e.sentJobs()
        assertThat(jobs).hasSize(2) // 10 + 2 labels, never 12 jobs
        assertThat(indexes(jobs[0], 0x1B, 0x69, 0x7A)).hasSize(10)
        assertThat(indexes(jobs[1], 0x1B, 0x69, 0x7A)).hasSize(2)
        assertThat(indexes(jobs[0], 0x1B, 0x69, 0x41).map { jobs[0][it + 3].toInt() }.toSet()).containsExactly(1) // cut after each
        // Cut at the end only: the interval is the chunk size.
        val e2 = env(Behaviour())
        e2.controller.print(e2.printer.id, "ql-c62", labels(4), app.fieldtick.sessions.model.BrotherBatchOptions(chain = true, cutAtEndOnly = true))
        val j = e2.sentJobs().single()
        assertThat(indexes(j, 0x1B, 0x69, 0x41).map { j[it + 3].toInt() }.toSet()).containsExactly(4)
        assertThat(e2.rasterized).hasSize(4)
    }

    @Test fun aBatchPrintsEveryLabelAsItsOwnJobAndFinishes() {
        val b = Behaviour()
        val e = env(b)
        e.controller.print(e.printer.id, "ql-c62", labels(3), one)
        val job = e.controller.job.value as BrotherJobUi.Finished
        assertThat(job.total).isEqualTo(3)
        assertThat(job.unconfirmed).isFalse()
        assertThat(e.sentJobs()).hasSize(3)
        assertThat(e.links).hasSize(3)
        assertThat(e.links.all { it.closed }).isTrue()
        assertThat(e.rasterized).hasSize(3)
        assertThat(e.controller.printers.value.single().isDefault).isTrue()
    }

    @Test fun failureStopsAtTheLabelAndResumeContinuesFromIt() {
        val b = Behaviour()
        val e = env(b)
        b.e2 = 0x10 // cover open from the start
        e.controller.print(e.printer.id, "ql-c62", labels(3), one)
        val failed = e.controller.job.value as BrotherJobUi.Failed
        assertThat(failed.done).isEqualTo(0)
        assertThat((failed.failure as BrotherFailure.PrinterReported).errors).containsExactly(BrotherError.COVER_OPEN)
        assertThat(e.sentJobs()).isEmpty()
        b.e2 = 0
        e.controller.resume()
        assertThat(e.controller.job.value).isInstanceOf(BrotherJobUi.Finished::class.java)
        assertThat(e.sentJobs()).hasSize(3) // nothing printed twice, nothing missing
    }

    @Test fun resumeAfterAMidBatchFailureDoesNotReprintEarlierLabels() {
        val b = Behaviour()
        val e = env(b)
        val original = e.controller
        e.controller.print(e.printer.id, "ql-c62", labels(2), one)
        assertThat(original.job.value).isInstanceOf(BrotherJobUi.Finished::class.java)
        original.clearJob()
        b.e2 = 0x10
        original.print(e.printer.id, "ql-c62", labels(3), one) // one job per label (the default chains them into one job)
        val failed = original.job.value as BrotherJobUi.Failed
        assertThat(failed.done).isEqualTo(0)
        b.e2 = 0
        original.skipFailed() // skip label 1, print 2 and 3
        assertThat(original.job.value).isInstanceOf(BrotherJobUi.Finished::class.java)
        assertThat(e.sentJobs()).hasSize(2 + 2)
    }

    @Test fun wrongRollOffersTheLoadedLayoutAndResumeUsesIt() {
        val b = Behaviour().apply { loadedWidth = 29 }
        val e = env(b)
        e.controller.print(e.printer.id, "ql-c62", labels(2), one)
        val failed = e.controller.job.value as BrotherJobUi.Failed
        val wrong = failed.failure as BrotherFailure.WrongMedia
        assertThat(wrong.needed.id).isEqualTo("ql-c62")
        assertThat(failed.suggestedMedia!!.id).isEqualTo("ql-c29")
        assertThat(e.sentJobs()).isEmpty()
        e.controller.resume("ql-c29")
        assertThat(e.controller.job.value).isInstanceOf(BrotherJobUi.Finished::class.java)
        assertThat(e.rasterized.last()).startsWith("ql-c29:")
        // The print information command names the 29 mm roll (width byte 0x1D).
        val job = e.sentJobs().first()
        val i = job.toList().windowed(3).indexOfFirst { it == listOf(0x1B.toByte(), 'i'.code.toByte(), 'z'.code.toByte()) }
        assertThat(job[i + 5].toInt()).isEqualTo(29)
    }

    @Test fun aSilentWifiPrinterIsReportedAsSentUnconfirmed() {
        val b = Behaviour().apply { answersStatus = false; completes = false }
        val e = env(b)
        e.controller.print(e.printer.id, "ql-c62", labels(2), one)
        val done = e.controller.job.value as BrotherJobUi.Finished
        assertThat(done.unconfirmed).isTrue()
        assertThat(e.sentJobs()).hasSize(2)
    }

    @Test fun bluetoothNeedsAStatusReply() {
        val b = Behaviour().apply { answersStatus = false }
        val e = env(b, link = LinkKind.BLUETOOTH_SPP)
        e.controller.print(e.printer.id, "ql-c62", labels(1), one)
        assertThat((e.controller.job.value as BrotherJobUi.Failed).failure).isEqualTo(BrotherFailure.NoStatus)
        assertThat(e.sentJobs()).isEmpty()
    }

    @Test fun unreachablePrinterFailsTheLabelNotTheApp() {
        val b = Behaviour().apply { openFails = BrotherException(BrotherFailure.Unreachable("timeout")) }
        val e = env(b)
        e.controller.print(e.printer.id, "ql-c62", labels(2), one)
        assertThat((e.controller.job.value as BrotherJobUi.Failed).failure).isInstanceOf(BrotherFailure.Unreachable::class.java)
        e.controller.cancel()
        e.controller.clearJob()
        assertThat(e.controller.job.value).isEqualTo(BrotherJobUi.Idle)
        e.controller.resume() // nothing to resume after a stop
        assertThat(e.controller.job.value).isEqualTo(BrotherJobUi.Idle)
    }

    @Test fun unsupportedStockForTheModelIsRefused() {
        val e = env(Behaviour())
        e.controller.print(e.printer.id, "ql-c102", labels(1), one) // 102 mm needs a QL-11xx
        e.controller.print("no-such-printer", "ql-c62", labels(1))
        e.controller.print(e.printer.id, "ql-c62", emptyList(), one)
        assertThat(e.controller.job.value).isEqualTo(BrotherJobUi.Idle)
        assertThat(e.links).isEmpty()
    }

    @Test fun statusRefreshTellsWhatIsLoadedOrWhyNot() {
        val b = Behaviour().apply { loadedWidth = 29 }
        val e = env(b)
        e.controller.refreshStatus(e.printer.id)
        val ready = e.controller.printers.value.single().readiness as PrinterReadiness.Ready
        assertThat(ready.loaded!!.id).isEqualTo("ql-c29")
        assertThat(ready.errors).isEmpty()

        b.e2 = 0x10
        assertThat((e.controller.queryReadiness(e.printer) as PrinterReadiness.Ready).errors).containsExactly(BrotherError.COVER_OPEN)

        b.answersStatus = false
        assertThat(e.controller.queryReadiness(e.printer)).isEqualTo(PrinterReadiness.NoStatus)
        assertThat(e.controller.queryReadiness(e.printer.copy(link = LinkKind.BLUETOOTH_SPP))).isEqualTo(PrinterReadiness.Unreachable(BrotherFailure.NoStatus))

        b.openFails = BrotherException(BrotherFailure.Unreachable("x"))
        assertThat(e.controller.queryReadiness(e.printer)).isInstanceOf(PrinterReadiness.Unreachable::class.java)
    }

    @Test fun withoutPermissionNothingIsAskedAndTheReasonIsShown() {
        // Bluetooth: the runtime permission applies on every Android version this app supports.
        val e = env(Behaviour(), link = LinkKind.BLUETOOTH_SPP, permissions = false)
        e.controller.refreshStatus(e.printer.id)
        assertThat(e.links).isEmpty()
        val r = e.controller.printers.value.single().readiness as PrinterReadiness.Unreachable
        assertThat(r.failure).isEqualTo(BrotherFailure.PermissionDenied(PermissionKind.BLUETOOTH))
        assertThat(e.controller.requiredPermissions(e.printer.id)).containsExactly(android.Manifest.permission.BLUETOOTH_CONNECT)
    }

    @Test fun anUnexpectedLinkErrorReportsTheFailureInsteadOfCrashingOrStayingChecking() {
        // Not a BrotherException (an OEM Bluetooth stack quirk): the status check runs in the app scope, so a leak
        // here would take the whole app down and leave the printer on "Checking" (refusing every later refresh).
        val b = Behaviour()
        val e = env(b)
        val failing = BrotherPrintController(
            e.store, BrotherLinks(ctx, localNetworkGranted = { true }, bluetoothConnectGranted = { true }),
            UiPrefsStore.create(ctx, scope, "ui_ctl_${System.nanoTime()}"), scope, io = Dispatchers.Unconfined,
            openLink = { throw IllegalStateException("stack quirk") },
        )
        failing.refreshStatus(e.printer.id)
        val r = failing.printers.value.single().readiness as PrinterReadiness.Unreachable
        assertThat(r.failure).isEqualTo(BrotherFailure.Unreachable("stack quirk"))
        // Not stuck: a second refresh asks again.
        failing.refreshStatus(e.printer.id)
        assertThat(failing.printers.value.single().readiness).isInstanceOf(PrinterReadiness.Unreachable::class.java)
    }

    @Test fun statusChecksOfSeveralPrintersFinishingTogetherAreAllKept() {
        // Each check finishes on its own IO thread; the results must not overwrite one another (a lost update left a
        // printer on "Checking" for good).
        val n = 8
        repeat(5) { round ->
            val prefs = ctx.getSharedPreferences("ctl_many_${round}_${System.nanoTime()}", Context.MODE_PRIVATE)
            val store = BrotherPrinterStore(prefs)
            val printers = List(n) { i -> store.add(BrotherPrinter("", "QL $i", model, LinkKind.WIFI_TCP, host = "192.0.2.${10 + i}")) }
            val together = java.util.concurrent.CyclicBarrier(n)
            val controller = BrotherPrintController(
                store, BrotherLinks(ctx, localNetworkGranted = { true }, bluetoothConnectGranted = { true }),
                UiPrefsStore.create(ctx, scope, "ui_ctl_${System.nanoTime()}"), CoroutineScope(SupervisorJob() + Dispatchers.IO), io = Dispatchers.IO,
                openLink = {
                    val inner = ScriptedLink { w, self -> if (w.size == 3 && w[2].toInt() == 'S'.code) self.reply(qlStatus(model)) }
                    object : app.fieldtick.brother.PrinterLink {
                        override fun write(bytes: ByteArray) = inner.write(bytes)
                        override fun read(maxBytes: Int, timeoutMs: Int) = inner.read(maxBytes, timeoutMs)
                        override fun close() {
                            inner.close()
                            // Every check returns its result at the same moment.
                            runCatching { together.await(30, java.util.concurrent.TimeUnit.SECONDS) }
                        }
                    }
                },
            )
            printers.forEach { controller.refreshStatus(it.id) }
            // Wait until every printer has a result. [printers] is combined on an IO thread and can lag the refreshes: its
            // first snapshot (all Unknown, taken before any refresh) has no "Checking" in it either, so "none Checking"
            // alone accepted that snapshot on a loaded machine. A lost update stays on Checking and fails at the bound.
            val settled = runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(60_000) {
                    controller.printers.first { list ->
                        list.size == n && list.none { it.readiness == PrinterReadiness.Checking || it.readiness == PrinterReadiness.Unknown }
                    }
                }
            }
            assertWithMessage("round $round: ${controller.printers.value.map { it.readiness }}").that(settled).isNotNull()
            settled!!.forEach { assertWithMessage("round $round: ${it.name}").that(it.readiness).isInstanceOf(PrinterReadiness.Ready::class.java) }
        }
    }

    @Test fun labelChoicesAreRemembered() = runBlocking {
        val e = env(Behaviour())
        assertThat(e.controller.fieldsMask.value).isEqualTo(app.fieldtick.qr.label.LabelFields.DEFAULT.toMask())
        e.controller.setFieldsMask(255)
        val deadline = System.currentTimeMillis() + 3_000
        while (e.controller.fieldsMask.value != 255 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertThat(e.controller.fieldsMask.value).isEqualTo(255)
        // The default mask keeps the location off.
        assertThat(app.fieldtick.qr.label.LabelFields.fromMask(app.fieldtick.model.SettingsRegistry.UiDefaults.LABEL_FIELDS_MASK).location).isFalse()
    }

}
