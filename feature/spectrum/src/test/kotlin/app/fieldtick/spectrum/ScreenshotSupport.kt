package app.fieldtick.spectrum

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import app.fieldtick.signal.spectrum.SpectrumData
import com.github.takahirom.roborazzi.captureRoboImage

enum class TestTheme { LIGHT, DARK, SUNLIGHT }

/** Fixed (non-dynamic) schemes so screenshots are deterministic. */
private val darkScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFF8BD0F0),
    onPrimary = Color(0xFF003546),
    primaryContainer = Color(0xFF004D64),
    onPrimaryContainer = Color(0xFFBEE9FF),
    secondaryContainer = Color(0xFF354A53),
    onSecondaryContainer = Color(0xFFCFE6F1),
    tertiary = Color(0xFFFFB0C8),
    surface = Color(0xFF0F1417),
    surfaceContainerLow = Color(0xFF171C1F),
    surfaceContainer = Color(0xFF1B2023),
    surfaceContainerHigh = Color(0xFF252B2E),
    surfaceContainerHighest = Color(0xFF303639),
    onSurface = Color(0xFFDEE3E6),
    onSurfaceVariant = Color(0xFFBFC8CC),
    outline = Color(0xFF899296),
    outlineVariant = Color(0xFF40484C),
    background = Color(0xFF0F1417),
    inverseSurface = Color(0xFFDEE3E6),
    inverseOnSurface = Color(0xFF2C3134),
)

private val lightScheme: ColorScheme = expressiveLightColorScheme().copy(
    primary = Color(0xFF00658A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC2E8FF),
    onPrimaryContainer = Color(0xFF004C69),
    secondaryContainer = Color(0xFFD3E5F2),
    onSecondaryContainer = Color(0xFF384954),
    tertiary = Color(0xFFA23F6E),
    surface = Color(0xFFF6FAFE),
    surfaceContainerLow = Color(0xFFF0F4F8),
    surfaceContainer = Color(0xFFEAEEF2),
    surfaceContainerHigh = Color(0xFFE4E9ED),
    surfaceContainerHighest = Color(0xFFDFE3E7),
    onSurface = Color(0xFF171C1F),
    onSurfaceVariant = Color(0xFF40484C),
    outline = Color(0xFF70787D),
    outlineVariant = Color(0xFFC0C8CD),
    background = Color(0xFFF6FAFE),
)

/** Sunlight mode: near-black on white, saturated primary, strong outlines. */
private val sunlightScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF00354D),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF00354D),
    onPrimaryContainer = Color.White,
    secondaryContainer = Color(0xFFDDE3E8),
    onSecondaryContainer = Color.Black,
    tertiary = Color(0xFF7A0040),
    surface = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF1F3F5),
    surfaceContainerHigh = Color(0xFFE8EBEE),
    surfaceContainerHighest = Color(0xFFDDE1E4),
    onSurface = Color.Black,
    onSurfaceVariant = Color(0xFF1E2427),
    outline = Color(0xFF30383C),
    outlineVariant = Color(0xFF6A7377),
    background = Color.White,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TestThemed(theme: TestTheme, fontScale: Float? = null, content: @Composable () -> Unit) {
    val scheme = when (theme) {
        TestTheme.LIGHT -> lightScheme
        TestTheme.DARK -> darkScheme
        TestTheme.SUNLIGHT -> sunlightScheme
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
        if (fontScale != null) {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) { ThemeSurface(content) }
        } else ThemeSurface(content)
    }
}

/** Every screen of the app sits on the theme surface; a dark fixture without it would sit on the white test window. */
@Composable
private fun ThemeSurface(content: @Composable () -> Unit) = Surface(color = MaterialTheme.colorScheme.background, content = content)

fun shot(name: String, theme: TestTheme = TestTheme.LIGHT, fontScale: Float? = null, content: @Composable () -> Unit) {
    // Dialogs and sheets are their own windows and ignore a LocalDensity override: scale the real configuration too.
    if (fontScale != null) org.robolectric.RuntimeEnvironment.setFontScale(fontScale)
    captureRoboImage("build/outputs/roborazzi/$name.png") {
        TestThemed(theme, fontScale, content)
    }
}

private var versionCounter = 1L

fun series(id: String, data: SpectrumData, label: String) =
    SpectrumSeries(id, versionCounter++, data, label, realTimeS = data.liveTimeS * 1.003)

/** A complete state with real analysis output (the production [SpectrumAnalysis] on the synthetic data). */
fun stateFor(
    current: SpectrumSeries,
    background: SpectrumSeries? = null,
    compare: SpectrumSeries? = null,
    view: SpectrumViewOptions = SpectrumViewOptions(),
    highContrast: Boolean = false,
): SpectrumUiState = SpectrumUiState(
    spectrum = current,
    background = background,
    compare = compare,
    view = view,
    analysis = SpectrumAnalysis.analyze(current, background, subtractForPeaks = view.subtractBackground),
    autoRefreshS = 10,
    live = true,
    deviceLabel = "RC-110",
    highContrast = highContrast,
    defaultSnapshotName = fixtureSnapshotName(),
)

/** Default snapshot name as the app builds it ("Spectrum 23 Dec 14:05" / "Spektrum 23. 12. 14:05"), in the scene's locale. */
fun fixtureSnapshotName(): String = when (java.util.Locale.getDefault().language) {
    "cs", "sk" -> "Spektrum 23. 12. 14:05"
    else -> "Spectrum 23 Dec 14:05"
}
