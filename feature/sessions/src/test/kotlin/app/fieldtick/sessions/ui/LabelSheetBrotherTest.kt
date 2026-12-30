package app.fieldtick.sessions.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import app.fieldtick.brother.BrotherFailure
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import app.fieldtick.qr.label.LabelContent
import app.fieldtick.qr.label.LabelFields
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.model.BrotherJobUi
import app.fieldtick.sessions.model.BrotherPrinterUi
import app.fieldtick.sessions.model.LabelPrintPort
import app.fieldtick.sessions.model.PrinterReadiness
import app.fieldtick.sessions.model.SessionsDisplay
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h900dp-xhdpi")
class LabelSheetBrotherTest {
    @get:Rule val rule = createComposeRule()

    private class FakePort(printer: BrotherPrinterUi?) : LabelPrintPort {
        override val printers = MutableStateFlow(listOfNotNull(printer))
        override val job = MutableStateFlow<BrotherJobUi>(BrotherJobUi.Idle)
        override val fieldsMask: StateFlow<Int> = MutableStateFlow(LabelFields.DEFAULT.toMask())
        val printed = ArrayList<Triple<String, String, List<LabelContent>>>()
        val masks = ArrayList<Int>()
        var resumed: String? = "unset"
        var opened = 0
        override fun setFieldsMask(mask: Int) { masks += mask }
        override fun requiredPermissions(printerId: String) = emptyList<String>()
        override fun refreshStatus(printerId: String) {}
        val optionsSeen = ArrayList<app.fieldtick.sessions.model.BrotherBatchOptions>()
        override fun print(printerId: String, mediaId: String, labels: List<LabelContent>, options: app.fieldtick.sessions.model.BrotherBatchOptions) { printed += Triple(printerId, mediaId, labels); optionsSeen += options }
        override fun resume(mediaId: String?) { resumed = mediaId }
        override fun skipFailed() {}
        override fun cancel() {}
        override fun clearJob() { job.value = BrotherJobUi.Idle }
        override fun openPrinters() { opened++ }
    }

    private val find = FakeData.findJachymov.copy(uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f01")

    private val ql = BrotherPrinterUi(
        id = "p1", name = "Lab QL", model = BrotherModel.QL_820NWB, link = LinkKind.WIFI_TCP, address = "192.0.2.50", defaultMediaId = null,
        readiness = PrinterReadiness.Ready(BrotherMedias.byId("ql-c62"), 62, emptySet(), null), isDefault = true,
    )

    /**
     * The preview is rendered off the main thread and the sheet grows when it arrives, so a coordinate click right after a scroll can
     * land on what moved in. A semantics click does not depend on where the node is on screen.
     */
    private fun SemanticsNodeInteraction.tap() {
        performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    /**
     * Scrolls to the node and checks it is on screen. The preview bitmap is produced on Dispatchers.Default, which `waitForIdle`
     * does not wait for; when it arrives the sheet grows and can push an already scrolled-to node out of view. Poll until the layout
     * has settled instead of asserting once.
     */
    private fun SemanticsNodeInteraction.scrollToAndAssertDisplayed() {
        rule.waitUntil(timeoutMillis = 10_000) {
            runCatching { performScrollTo().assertIsDisplayed() }.isSuccess
        }
    }

    private fun show(port: LabelPrintPort?, onRequest: (app.fieldtick.sessions.model.LabelRequest) -> Unit = {}) = rule.setContent {
        CompositionLocalProvider(LocalLabelPrint provides port) {
            LabelSheet(finds = listOf(find), display = SessionsDisplay(), onRequest = onRequest, onDismiss = {})
        }
    }

    @Test fun printOnBrotherSendsTheLabelsOnTheLoadedStock() {
        val port = FakePort(ql)
        show(port)
        rule.waitForIdle()
        rule.onNodeWithText("Print on Brother").tap()
        assertThat(port.printed).hasSize(1)
        val (printer, media, labels) = port.printed.single()
        assertThat(printer).isEqualTo("p1")
        assertThat(media).isEqualTo("ql-c62") // the loaded roll
        assertThat(labels).hasSize(1)
        // Defaults: location and person stay off the label (labels travel with the samples).
        assertThat(labels.single().locationText).isEmpty()
        assertThat(labels.single().person).isEmpty()
        assertThat(labels.single().showId).isTrue()
    }

    @Test fun tiledModeHasTwoDifferentlyNamedHeadings() {
        show(FakePort(null))
        rule.waitForIdle()
        rule.onNodeWithText("Tiled for cutting").performScrollTo().tap()
        rule.waitForIdle()
        rule.onNodeWithText("Label format").assertExists()
        rule.onNodeWithText("Tile size").assertExists()
        assertThat(rule.onAllNodesWithTextCount("Label size")).isEqualTo(0)
    }

    @Config(qualifiers = "cs-w412dp-h900dp-xhdpi")
    @Test fun targetToggleSegmentsAreEquallyTallAtLargeCzechFont() {
        rule.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(
                LocalLabelPrint provides FakePort(ql),
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, 1.5f),
            ) { LabelSheet(finds = listOf(find), display = SessionsDisplay(), onRequest = {}, onDismiss = {}) }
        }
        rule.waitForIdle()
        val a = rule.onNodeWithText("Brother").fetchSemanticsNode().boundsInRoot
        val b = rule.onNodeWithText("PDF či tisk").fetchSemanticsNode().boundsInRoot
        // One line each: the labels fit, so neither wraps and the segments (their text boxes) are as tall as each other.
        assertThat(b.height).isEqualTo(a.height)
    }

    @Test fun locationIsOffByDefaultAndChoosingItWarns() {
        val port = FakePort(ql)
        show(port)
        rule.waitForIdle()
        assertThat(rule.onAllNodesWithTextCount("The coordinates are printed on the label")).isEqualTo(0)
        rule.onNodeWithText("Location").performScrollTo().tap()
        rule.waitForIdle()
        assertThat(port.masks.last() and 16).isEqualTo(16)
        rule.onNodeWithText("Print on Brother").tap()
        assertThat(port.printed.single().third.single().locationText).isNotEmpty()
    }

    @Test fun withoutAPrinterTheSheetOffersPdfAndAnAddPrinterLink() {
        val port = FakePort(null)
        val requests = ArrayList<app.fieldtick.sessions.model.LabelRequest>()
        show(port) { requests += it }
        rule.waitForIdle()
        rule.onNodeWithText("Save PDF").assertIsDisplayed()
        rule.onNodeWithText("Add a printer").performScrollTo().tap()
        assertThat(port.opened).isEqualTo(1)
        rule.onNodeWithText("Print").tap()
        assertThat(requests.single().labels).hasSize(1)
    }

    @Test fun copiesMultiplyTheLabelsAndExplainUnavailableDetails() {
        val port = FakePort(ql)
        show(port)
        rule.waitForIdle()
        // The reason is on the disabled chip itself, not only in a line further down the scrolling sheet.
        rule.onNodeWithText("Radiation chain \u00b7 no spectrum", substring = true).assertExists()
        rule.onNodeWithText("Person \u00b7 no name set", substring = true).assertExists()
        rule.onNodeWithText("Radiation chain: none of the selected finds has a spectrum measurement.", substring = true).scrollToAndAssertDisplayed()
        rule.onNodeWithText("Person: set your name in Settings › Sharing.").scrollToAndAssertDisplayed()
        rule.onNodeWithContentDescription("One copy more").performScrollTo().tap()
        rule.waitForIdle()
        rule.onNodeWithText("2 labels, chain print, cut after each").scrollToAndAssertDisplayed()
        rule.onNodeWithText("Print on Brother").assertIsEnabled().tap()
        rule.waitForIdle()
        assertThat(port.printed.single().third).hasSize(2) // one for the bag, one for the sample
        assertThat(port.optionsSeen.single().chain).isTrue()
        assertThat(port.optionsSeen.single().cutAtEndOnly).isFalse()
    }

    @Test fun failedJobOffersTheLoadedLayoutAndRetry() {
        val port = FakePort(ql)
        show(port) // a stale job from an earlier sheet is cleared at open ...
        rule.waitForIdle()
        port.job.value = BrotherJobUi.Failed( // ... a failure while this sheet is open is shown
            "Lab QL", 1, 3, "Find", BrotherFailure.WrongMedia(app.fieldtick.brother.LoadedMedia.Known(BrotherMedias.byId("ql-c29")!!), BrotherMedias.byId("ql-c62")!!), BrotherMedias.byId("ql-c29"),
        )
        rule.waitForIdle()
        rule.onNodeWithText("Stopped at label 2 of 3").assertIsDisplayed()
        rule.onNodeWithText("Wrong roll: 29\u00a0mm continuous roll loaded, this label needs 62\u00a0mm continuous roll.").assertIsDisplayed()
        rule.onNodeWithText("Use 29\u00a0mm continuous roll").tap()
        assertThat(port.resumed).isEqualTo("ql-c29")
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextCount(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text, substring = true)).fetchSemanticsNodes().size
}
