package app.fieldtick.sessions.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import app.fieldtick.sessions.fixtures.FakeData
import app.fieldtick.sessions.photo.LocalPhotoLoader
import app.fieldtick.sessions.ui.theme.LocalDisplayZone
import app.fieldtick.sessions.ui.theme.SessionsPreviewTheme
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage

/** Curated screenshots are committed under `feature/sessions/screenshots/`; the rest go to build/. */
fun shotPath(name: String, curated: Boolean = false): String =
    if (curated) "screenshots/$name.png" else "build/outputs/roborazzi/$name.png"

/** Wraps [content] in the preview theme with pinned zone, synthetic photos and an optional font scale. */
@Composable
fun ShotFrame(dark: Boolean = false, sunlight: Boolean = false, fontScale: Float = 1f, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    CompositionLocalProvider(
        LocalDisplayZone provides FakeData.zone,
        LocalPhotoLoader provides FakeData.FakePhotoLoader(),
        LocalDensity provides Density(d.density, fontScale),
    ) {
        SessionsPreviewTheme(dark = dark, sunlight = sunlight) {
            Surface(color = MaterialTheme.colorScheme.surface) { content() }
        }
    }
}

fun ComposeContentTestRule.snap(
    name: String,
    curated: Boolean = false,
    dark: Boolean = false,
    sunlight: Boolean = false,
    fontScale: Float = 1f,
    /** Runs after the content is set, for content that loads on a background thread (waitForIdle does not wait for it). */
    settle: ComposeContentTestRule.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    setContent { ShotFrame(dark, sunlight, fontScale, content) }
    waitForIdle()
    settle()
    waitForIdle()
    // Curated references are committed, so they are stored downscaled (still legible, much smaller).
    onRoot().captureRoboImage(
        shotPath(name, curated),
        roborazziOptions = RoborazziOptions(recordOptions = RoborazziOptions.RecordOptions(resizeScale = if (curated) 0.6 else 1.0)),
    )
}

/** The app localises the isotope hint before it reaches the UI, so fixtures hand over it in the test locale too. */
fun sampleIsotopeHint(): String = when (java.util.Locale.getDefault().language) {
    "cs" -> "Uranová řada, střední jistota (Bi-214 609 keV, Pb-214 352 keV)"
    "sk" -> "Uránový rad, stredná istota (Bi-214 609 keV, Pb-214 352 keV)"
    else -> "Uranium series, medium confidence (Bi-214 609 keV, Pb-214 352 keV)"
}
