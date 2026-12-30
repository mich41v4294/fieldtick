package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.fieldtick.brother.BrotherMedias
import app.fieldtick.brother.BrotherModel
import app.fieldtick.brother.LinkKind
import app.fieldtick.qr.label.LabelFields
import app.fieldtick.sessions.fixtures.CatalogueFixtures
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.fixtures.FakeMap
import app.fieldtick.sessions.model.BrotherJobUi
import app.fieldtick.sessions.model.BrotherPrinterUi
import app.fieldtick.sessions.model.CatalogueUiState
import app.fieldtick.sessions.model.FindDetailUiState
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.FindsUiState
import app.fieldtick.sessions.model.LabelPrintPort
import app.fieldtick.sessions.model.PrinterReadiness
import app.fieldtick.sessions.model.RockRankingUiState
import app.fieldtick.sessions.model.RocksView
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.SessionsDisplay
import app.fieldtick.sessions.model.SessionsUiState
import app.fieldtick.sessions.model.SpectrumHint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Audit matrix (no goldens: build/roborazzi-baseline/build/outputs/roborazzi/am_*): the records screens at a narrow phone with the
 * largest font, and at tablet width, in en/cs/sk and light/dark. Each subclass is one cell of the matrix.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class AuditMatrixBase(private val tag: String, private val dark: Boolean, private val font: Float) {
    @get:Rule val rule = createComposeRule()
    private val actions = object : SessionsActions {}
    private val items = CatalogueFixtures.demo()

    private fun shot(name: String, content: @Composable () -> Unit) = rule.snap("am_${name}_$tag", dark = dark, fontScale = font, content = content)
    private fun shotLater(name: String, content: @Composable () -> Unit) {
        rule.setContent { ShotFrame(dark, false, font, content) }
        rule.waitForIdle(); Thread.sleep(2500); rule.waitForIdle()
        rule.onRoot().captureRoboImage(shotPath("am_${name}_$tag"))
    }

    private class FakePort : LabelPrintPort {
        override val printers = MutableStateFlow(
            listOf(
                BrotherPrinterUi(
                    id = "p1", name = "Lab QL", model = BrotherModel.QL_820NWB, link = LinkKind.WIFI_TCP, address = "192.0.2.50", defaultMediaId = null,
                    readiness = PrinterReadiness.Ready(BrotherMedias.byId("ql-c62"), 62, emptySet(), null), isDefault = true,
                ),
            ),
        )
        override val job = MutableStateFlow<BrotherJobUi>(BrotherJobUi.Idle)
        override val fieldsMask: StateFlow<Int> = MutableStateFlow(LabelFields.DEFAULT.toMask())
        override fun setFieldsMask(mask: Int) {}
        override fun requiredPermissions(printerId: String) = emptyList<String>()
        override fun refreshStatus(printerId: String) {}
        override fun print(printerId: String, mediaId: String, labels: List<app.fieldtick.qr.label.LabelContent>, options: app.fieldtick.sessions.model.BrotherBatchOptions) {}
        override fun resume(mediaId: String?) {}
        override fun skipFailed() {}
        override fun cancel() {}
        override fun clearJob() {}
        override fun openPrinters() {}
    }

    private val detail = SessionDetailUiState(
        header = FakeData.jachymovHeader, chart = FakeData.chart, finds = listOf(FakeData.findJachymov, FakeData.findQuarry),
        events = FakeData.events, hottestLat = 50.372912, hottestLon = 12.918640,
    )
    private val findState = FindDetailUiState(
        find = FakeData.findJachymov, otherRocks = listOf(FakeData.rockShort),
        spectrum = SpectrumHint(7, sampleIsotopeHint(), 300.0), blurMeters = 500, placeName = "Jáchymov",
    )

    @Test fun sessions() = shot("sessions") { SessionsScreen(SessionsUiState(items = FakeData.sessions), actions) }
    @Test fun sessionsEmpty() = shot("sessions_empty") { SessionsScreen(SessionsUiState(items = emptyList()), actions) }
    @Test fun sessionDetail() = shot("session_detail") { SessionDetailScreen(detail, object : SessionDetailActions {}, mapSlot = { FakeMap(it) }) }
    @Test fun finds() = shot("finds") { FindsScreen(FindsUiState(FakeData.finds, FindOrder.SCORE), object : FindsActions {}) }
    @Test fun findsEmpty() = shot("finds_empty") { FindsScreen(FindsUiState(emptyList()), object : FindsActions {}) }
    @Test fun findDetail() = shot("find_detail") { FindDetailScreen(findState, object : FindDetailActions {}, mapSlot = { FakeMap(it) }) }
    @Test fun shareCard() = shot("share_card") { ShareCardContent(FakeData.findJachymov.copy(isPrivate = false), SessionsDisplay(observerName = "Alex"), 500, "Jáchymov", onShare = {}) }
    @Test fun export() = shot("export") { ExportSheetContent(hasTrack = true, exporting = SessionExportFormat.GPX, onExport = { _, _, _ -> }) }
    @Test fun zhava() = shot("zhava") { androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) { ZhavaMistaContent(500, {}, { "summary" }, isPrivate = true, onOpenMap = {}, onExportTrack = {}) } }
    @Test fun trip() = shot("trip") { TripShareContent(1, "Sunday walk", "Alex", onConfirm = {}, groupPeople = 3, groupPublicLines = app.fieldtick.sessions.model.GroupShareLines(listOf("Jana"), listOf("Petr"), 2)) }
    @Test fun ranking() = shot("ranking") { RockRankingScreen(RockRankingUiState(FakeData.rocks, view = RocksView.RANKING), object : RockRankingActions {}) }
    @Test fun catalogue() = shot("catalogue") { RockRankingScreen(RockRankingUiState(FakeData.rocks, view = RocksView.CATALOGUE, catalogue = CatalogueUiState(items)), object : RockRankingActions {}) }
    @Test fun compare4() = shot("compare4") { RockCompareScreen(items.filter { it.find.id in listOf(1L, 2L, 3L, 5L) }, SessionsDisplay(), object : RockRankingActions {}, onClose = {}, onSheet = {}) }
    @Test fun mineralSheet() = shotLater("mineral_sheet") { MineralSheetContent(items, SessionsDisplay(), onRequest = {}) }
    private fun shotSheet(name: String, content: @Composable () -> Unit) {
        rule.setContent { ShotFrame(dark, false, font, content) }
        rule.waitForIdle(); Thread.sleep(2500); rule.waitForIdle()
        com.github.takahirom.roborazzi.captureScreenRoboImage(shotPath("am_${name}_$tag"))
    }
    @Test fun labelsBrother() = shotSheet("labels_brother") {
        CompositionLocalProvider(LocalLabelPrint provides FakePort()) {
            LabelSheet(finds = listOf(FakeData.findJachymov.copy(uuid = "0b6c2f1e-0c3a-4b8e-9f5d-2a7e1c4d8f01")), display = SessionsDisplay(), onRequest = {}, onDismiss = {})
        }
    }
    @Test fun labelsPdf() = shotSheet("labels_pdf") {
        LabelSheet(finds = FakeData.finds.take(5), display = SessionsDisplay(), onRequest = {}, onDismiss = {})
    }
}

@Config(qualifiers = "cs-rCZ-w360dp-h2600dp-xhdpi")
class AuditCs360Font20Dark : AuditMatrixBase("cs360_f20_dark", true, 2.0f)

@Config(qualifiers = "sk-rSK-w360dp-h2600dp-xhdpi")
class AuditSk360Font20Light : AuditMatrixBase("sk360_f20_light", false, 2.0f)

@Config(qualifiers = "w840dp-h1400dp-xhdpi")
class AuditEnTabletFont13Light : AuditMatrixBase("en_tablet_f13", false, 1.3f)

@Config(qualifiers = "cs-rCZ-w1000dp-h1000dp-xhdpi")
class AuditCsTabletDark : AuditMatrixBase("cs_tablet_dark", true, 1.0f)
