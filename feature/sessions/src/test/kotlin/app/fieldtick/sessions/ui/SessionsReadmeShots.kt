package app.fieldtick.sessions.ui

import android.util.Size
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.LevelColors
import app.fieldtick.designsystem.drawTopoBackdrop
import app.fieldtick.designsystem.topoColorsFrom
import app.fieldtick.export.ExportFind
import app.fieldtick.export.FindCard
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.profile.ElevationProfiles
import app.fieldtick.model.profile.ProfileInput
import app.fieldtick.sessions.model.ElevationProfileUi
import app.fieldtick.screenshotkit.PhoneTab
import app.fieldtick.screenshotkit.ReadmeShots
import app.fieldtick.screenshotkit.readmePhone
import app.fieldtick.sessions.card.FindCardStyle
import app.fieldtick.sessions.card.renderFindCard
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.fixtures.SyntheticPhotos
import app.fieldtick.sessions.model.FindOrder
import app.fieldtick.sessions.model.FindsUiState
import app.fieldtick.sessions.model.SessionDetailUiState
import app.fieldtick.sessions.photo.LocalPhotoLoader
import app.fieldtick.sessions.spectra.SessionSpectraUi
import app.fieldtick.sessions.spectra.SyntheticWalk
import app.fieldtick.sessions.spectra.blended
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import java.time.ZoneId
import java.util.Locale
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** README screenshots of finds, a session and a share card (run by `./gradlew readmeScreenshots`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = ReadmeShots.PHONE)
class SessionsReadmeShots {
    @get:Rule val compose = createComposeRule()

    @Composable
    private fun Locals(content: @Composable () -> Unit) = CompositionLocalProvider(
        LocalDisplayZone provides FakeData.zone,
        LocalPhotoLoader provides FakeData.FakePhotoLoader(),
        content = content,
    )

    private fun finds(dark: Boolean) = compose.readmePhone(if (dark) "phone_finds_dark" else "phone_finds", PhoneTab.RECORDS, dark = dark) {
        Locals { FindsScreen(FindsUiState(FakeData.finds, FindOrder.SCORE), object : FindsActions {}) }
    }

    @Test fun findsLight() = finds(dark = false)

    @Test fun findsDark() = finds(dark = true)

    @Test fun sessionDetail() = compose.readmePhone("phone_session_detail", PhoneTab.RECORDS, scrollDp = 560) {
        val state = SessionDetailUiState(
            header = FakeData.jachymovHeader,
            chart = FakeData.chart,
            finds = listOf(FakeData.findJachymov, FakeData.findQuarry),
            events = FakeData.events,
            hottestLat = 50.372912, hottestLon = 12.918640,
        )
        Locals { SessionDetailScreen(state, object : SessionDetailActions {}, mapSlot = { TopoTrackMap(it) }) }
    }

    /** The spectrogram card of a walk that recorded spectra (synthetic slices: thorium, then uranium, then potassium). */
    @Test fun sessionSpectrogram() = compose.readmePhone("phone_session_spectrogram", PhoneTab.RECORDS, scrollDp = SPECTROGRAM_SCROLL_DP) {
        val slices = SyntheticWalk.blended(FakeData.jachymovStart, count = 90, sliceSeconds = 180)
        val state = SessionDetailUiState(
            header = FakeData.jachymovHeader,
            chart = FakeData.chart,
            finds = listOf(FakeData.findJachymov, FakeData.findQuarry),
            events = FakeData.events,
            hottestLat = 50.372912, hottestLon = 12.918640,
            spectra = SessionSpectraUi(slices),
            profile = syntheticProfile(),
        )
        Locals { SessionDetailScreen(state, object : SessionDetailActions {}, mapSlot = { TopoTrackMap(it) }) }
    }

    /** The share card as it is posted (4:5, with a photo), in English. */
    @Test fun shareCard() {
        ReadmeShots.pinEnvironment()
        val card = FindCard.build(
            ExportFind(
                name = "Pitchblende with autunite, Svornost dump", wallMs = ReadmeShots.NOW - 2 * 3_600_000L, lat = 50.37291, lon = 12.91864,
                doseRateMicroSvH = 2.35, cps = 182.0, ratio = 14.2, device = "RC-110",
            ),
            locale = Locale.UK, zone = ZoneId.of("Europe/Prague"), placeName = "Jáchymov", blurMeters = 500,
            firmware = "4.15",
        )
        val style = FindCardStyle(levelLabel = "Elevated", rockLine = "Rock 1.84 ± 0.06 µSv/h net · settled")
        ReadmeShots.save(renderFindCard(SyntheticPhotos.rock(1600, 1200, seed = 3), card, style, Size(864, 1080)), "card_find_share")
    }
}

/** A made-up climb and descent over the walk's time span, with the dose bump of the hotspot. */
private fun syntheticProfile(): ElevationProfileUi {
    val n = 300
    val span = FakeData.jachymovEnd - FakeData.jachymovStart
    val inputs = List(n) { i ->
        val f = i / (n - 1.0)
        ProfileInput(
            FakeData.jachymovStart + (f * span).toLong(), f * 4_230.0, 50.37 + f * 0.01, 12.91 + f * 0.01,
            altitudeM = 640.0 + 70.0 * sin(f * 5.5) + 35.0 * f, pressureHpa = null,
            doseRateMicroSvH = if (i in 168..184) 1.6 else 0.13 + 0.02 * sin(i / 7.0),
        )
    }
    val p = ElevationProfiles.build(inputs)!!
    return ElevationProfileUi(p, p.points.map { if ((it.doseRateMicroSvH ?: 0.0) > 1.0) 0xFFD84315.toInt() else 0xFF2E7D5B.toInt() })
}

private const val SPECTROGRAM_SCROLL_DP = 1545

/** The session's map slot: the decorative topo backdrop with a dose-coloured walk across it. */
@Composable
private fun TopoTrackMap(modifier: Modifier) {
    val topo = topoColorsFrom(MaterialTheme.colorScheme)
    val casing = MaterialTheme.colorScheme.surface
    Canvas(modifier) {
        drawTopoBackdrop(topo, seed = 11)
        val levels = listOf(AlarmLevel.NONE, AlarmLevel.NONE, AlarmLevel.NOTICE, AlarmLevel.WARNING, AlarmLevel.NOTICE, AlarmLevel.NONE)
        val pts = (0..60).map { i ->
            val t = i / 60f
            Offset(size.width * (0.12f + 0.76f * t), size.height * (0.78f - 0.5f * sin(t * 2.6f) + 0.05f * sin(t * 17f)))
        }
        for (i in 1 until pts.size) drawLine(casing, pts[i - 1], pts[i], 7.dp.toPx(), StrokeCap.Round)
        for (i in 1 until pts.size) {
            drawLine(LevelColors.of(levels[(i * levels.size / pts.size).coerceAtMost(levels.lastIndex)]), pts[i - 1], pts[i], 4.5.dp.toPx(), StrokeCap.Round)
        }
        val hot = pts[36]
        drawCircle(Color.White, 9.dp.toPx(), hot)
        drawCircle(LevelColors.warning, 6.5.dp.toPx(), hot)
    }
}
