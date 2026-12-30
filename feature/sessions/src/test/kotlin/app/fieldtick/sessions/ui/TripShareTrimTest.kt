package app.fieldtick.sessions.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import app.fieldtick.export.KeptRange
import app.fieldtick.export.ShareTrim
import app.fieldtick.export.TrimSpec
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.SessionExportFormat
import app.fieldtick.sessions.model.TripShareOptions
import app.fieldtick.sessions.model.TrimWalk
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

/**
 * "Trim start and end" in the share sheets: a two-handle slider that starts where the Settings rule cuts, a map of what is cut
 * (here the plain sketch: the app passes its MapLibre map), a summary of what goes, and the choice reaches the export. Renders
 * go to `build/trim-share/` (no goldens).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h2400dp-xxhdpi")
class TripShareTrimTest {
    @get:Rule val compose = createComposeRule()

    private val t0 = 1_800_000_000_000L
    private var chosen: TripShareOptions? = null

    /** 10 minutes, 2 m/s along a gentle curve (made-up coordinates), a find 30 s in; positions only in the first [gpsUntilS] s. */
    private fun walk(gpsUntilS: Int = 600): TrimWalk {
        val n = 601
        val lat0 = 49.4
        val lon0 = 16.2
        fun north(i: Int) = 2.0 * i * cos(i / 400.0)
        fun east(i: Int) = 2.0 * i * sin(i / 400.0)
        return TrimWalk(
            sessionId = 7, title = "Ridge walk",
            wallMs = LongArray(n) { t0 + it * 1000L },
            lat = DoubleArray(n) { if (it <= gpsUntilS) lat0 + north(it) / 111_195.0 else Double.NaN },
            lon = DoubleArray(n) { if (it <= gpsUntilS) lon0 + east(it) / (111_195.0 * cos(Math.toRadians(lat0))) else Double.NaN },
            accuracyM = DoubleArray(n) { Double.NaN },
            doseRate = DoubleArray(n) { if (it == 300) 1.2 else 0.12 },
            cps = DoubleArray(n) { 12.0 },
            findTimes = longArrayOf(t0 + 30_000),
            storedDoseMicroSv = 0.02, storedDistanceM = 1_200.0,
        )
    }

    private fun showTrip(default: TrimSpec = TrimSpec(meters = 250), w: TrimWalk = walk(), dark: Boolean = false, fontScale: Float = 1f) {
        compose.setContent {
            ShotFrame(dark = dark, fontScale = fontScale) {
                TripShareContent(1, "Sunday walk", "", onConfirm = { chosen = it }, trimDefault = default, trimWalks = { listOf(w) })
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/trim-share").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** A handle as TalkBack sees it: an adjustable node with its own name and a spoken state. */
    private fun thumb(description: String): SemanticsNodeInteraction =
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress) and hasContentDescription(description))

    @Test fun theHandlesStartWhereTheSettingsRuleCutsAndTheSummarySaysWhatGoes() {
        showTrip()
        // The 250 m circles: 126 s (about 260 m along the curve) at the start, 73 s (250 m) at the end; the find made 30 s in is cut.
        compose.onNodeWithText("Cuts 260\u00A0m / 2\u00A0min from the start and 250\u00A0m / 1\u00A0min from the end. 1 find in the left-out parts is not shared.")
            .performScrollTo().assertExists()
        save("trip_share_trim_default_250m_light")
        compose.onNodeWithText("Share").performClick()
        assertThat(chosen!!.trim).isEqualTo(ShareTrim(TrimSpec(meters = 250), mapOf(7L to KeptRange(t0 + 126_000, t0 + 527_000))))
    }

    @Test fun draggingAHandleMovesTheCutAndTheExportFollows() {
        showTrip(default = TrimSpec.OFF)
        compose.onNodeWithText("The whole walk is shared", substring = true).performScrollTo().assertExists()
        thumb("Start of the shared part").performSemanticsAction(SemanticsActions.SetProgress) { it(240f) }
        thumb("End of the shared part").performSemanticsAction(SemanticsActions.SetProgress) { it(540f) }
        compose.waitForIdle()
        // The curve is ~510 m / ~210 m long; the shared jitter filter (2 m steps, 8 m gate, confirmed) ends each part a few metres short, shown rounded to 10 m.
        compose.onNodeWithText("Cuts 500\u00A0m / 4\u00A0min from the start and 200\u00A0m / 1\u00A0min from the end.", substring = true).performScrollTo().assertExists()
        thumb("Start of the shared part").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "4\u00A0min cut from the start"))
        thumb("End of the shared part").assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "1\u00A0min cut from the end"))
        save("trip_share_trim_dragged_light")
        compose.onNodeWithText("Share").performClick()
        assertThat(chosen!!.trim.ranges[7L]).isEqualTo(KeptRange(t0 + 240_000, t0 + 540_000))
    }

    @Test fun theHandlesNeverCrossOrCutEverything() {
        showTrip(default = TrimSpec.OFF)
        thumb("Start of the shared part").performSemanticsAction(SemanticsActions.SetProgress) { it(600f) }
        compose.waitForIdle()
        compose.onNodeWithText("Share").performClick()
        val r = chosen!!.trim.ranges.getValue(7L)
        // At least a tenth of the walk (a minute here) stays between the handles.
        assertThat(r.toMs - r.fromMs).isAtLeast(60_000L)
    }

    @Test fun aPartWithoutTwoPositionsCannotBeShared() {
        showTrip(default = TrimSpec.OFF, w = walk(gpsUntilS = 120))
        thumb("Start of the shared part").performSemanticsAction(SemanticsActions.SetProgress) { it(300f) }
        compose.waitForIdle()
        compose.onNodeWithText("Too little of the track would be left", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("Share").assertIsNotEnabled()
        compose.onNodeWithText("Save to…").assertIsNotEnabled()
        save("trip_share_trim_blocked_light")
        thumb("Start of the shared part").performSemanticsAction(SemanticsActions.SetProgress) { it(10f) }
        compose.waitForIdle()
        compose.onNodeWithText("Share").assertIsEnabled()
    }

    @Test fun aDefaultThatWouldLeaveNothingWaitsForTheUsersChoice() {
        // 1 km circles on a walk that never gets 1 km from its ends: nothing goes out until the handles move.
        showTrip(default = TrimSpec(meters = 1_000))
        compose.onNodeWithText("would leave nothing of this walk", substring = true).performScrollTo().assertExists()
        compose.onNodeWithText("Share").assertIsNotEnabled()
        compose.onNodeWithText("Save to…").assertIsNotEnabled()
        thumb("Start of the shared part").performSemanticsAction(SemanticsActions.SetProgress) { it(60f) }
        compose.waitForIdle()
        compose.onNodeWithText("Share").assertIsEnabled()
    }

    @Test fun theExportSheetPassesTheTrimWithEveryFormat() {
        var exported: Triple<SessionExportFormat, ExportTarget, ShareTrim>? = null
        compose.setContent {
            ShotFrame {
                ExportSheetContent(
                    hasTrack = true, exporting = null, onExport = { f, t, trim -> exported = Triple(f, t, trim) },
                    trimDefault = TrimSpec(meters = 250), trimWalks = { listOf(walk()) },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Cuts 260\u00A0m / 2\u00A0min", substring = true).assertExists()
        save("export_sheet_trim_250m_light")
        compose.onNode(hasContentDescription("Share GPX", substring = true)).performScrollTo().performClick()
        assertThat(exported!!.first).isEqualTo(SessionExportFormat.GPX)
        assertThat(exported!!.third.ranges[7L]).isEqualTo(KeptRange(t0 + 126_000, t0 + 527_000))
    }

    @Test fun czechDarkLargeFont() {
        RuntimeEnvironment.setQualifiers("+cs"); RuntimeEnvironment.setQualifiers("+night")
        showTrip(dark = true, fontScale = 1.5f)
        compose.onNodeWithText("Oříznout začátek a konec").performScrollTo().assertExists()
        compose.onNodeWithText("Odřízne 260\u00A0m / 2\u00A0min ze začátku a 250\u00A0m / 1\u00A0min z konce.", substring = true).performScrollTo().assertExists()
        save("trip_share_trim_cs_dark_font15")
    }
}
