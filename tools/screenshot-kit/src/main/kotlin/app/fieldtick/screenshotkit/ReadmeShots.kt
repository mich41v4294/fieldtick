package app.fieldtick.screenshotkit

import android.graphics.Bitmap
import android.view.View
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.model.DisplayConfig
import java.io.File
import java.util.Locale
import java.util.TimeZone
import org.robolectric.RuntimeEnvironment

/**
 * The README screenshot suite. Every module with curated demo data has one `*ReadmeShots` test
 * class; `./gradlew readmeScreenshots` runs only those classes (they are excluded from the normal
 * test run, see the root build script) and composes the framed images.
 *
 * Everything that could vary is pinned: the clock ([NOW]), the zone (Europe/Prague), the locale
 * (en-US unless a shot asks for another), dynamic colour (off, brand palettes), the animation clock.
 */
object ReadmeShots {
    /** 2026-12-23 14:00 UTC (15:00 in Prague). */
    const val NOW: Long = 1_798_034_400_000L

    /** Robolectric qualifiers of the phone shots: 412 × 892 dp at 2× (824 × 1784 px). */
    const val PHONE = "en-rUS-w412dp-h892dp-xhdpi"

    /** Czech variant of [PHONE]. */
    const val PHONE_CS = "cs-rCZ-w412dp-h892dp-xhdpi"

    /** The time shown in the phone status bar. */
    const val STATUS_TIME = "15:00"

    /** Language of this render pass (`-Dfieldtick.shot.locale`, set from `-Pfieldtick.shotLocale`); null = English. */
    fun shotLocale(): String? = System.getProperty("fieldtick.shot.locale")?.takeIf { it.isNotBlank() && it != "en" }

    /** Pins zone and default locale. Call before composing. */
    fun pinEnvironment(locale: Locale = Locale.US) {
        val shot = shotLocale()
        if (shot != null && locale == Locale.US) {
            // Store listing renders (-Pfieldtick.shotLocale=cs|sk): same scenes, resources of that language.
            RuntimeEnvironment.setQualifiers("+$shot")
            Locale.setDefault(Locale.forLanguageTag(shot))
            TimeZone.setDefault(TimeZone.getTimeZone("Europe/Prague"))
            return
        }
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Prague"))
        Locale.setDefault(locale)
    }

    /** Where raw shots go: `-Dfieldtick.readme.out` (set by the build), else `build/readme-raw`. */
    fun outDir(): File = (System.getProperty("fieldtick.readme.out")?.let(::File) ?: File("build/readme-raw")).apply { mkdirs() }

    /** Writes [bitmap] as `<name>.png` into [outDir]. */
    fun save(bitmap: Bitmap, name: String): File {
        require(bitmap.width > 100 && bitmap.height > 100) { "suspiciously small capture for $name" }
        return File(outDir(), "$name.png").also { f -> f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }
}

/**
 * The five tabs of the phone app's navigation bar (mirrors `AppRoot`'s `Tab.icon` / `Tab.selectedIcon`). The app draws the same
 * Rounded glyph in both states (the pill indicator shows the selection), so the kit does too: README images must not show an
 * Outlined/Rounded pair the app never draws. If the app later switches to a filled selected glyph, change `selectedIcon` here.
 */
enum class PhoneTab(val en: String, val cs: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    LIVE("Live", "Živě", Icons.Rounded.Sensors, Icons.Rounded.Sensors),
    MAP("Map", "Mapa", Icons.Rounded.Map, Icons.Rounded.Map),
    RECORDS("Records", "Záznamy", Icons.Rounded.Diamond, Icons.Rounded.Diamond),
    SPECTRUM("Spectrum", "Spektrum", Icons.Rounded.Equalizer, Icons.Rounded.Equalizer),
    SETTINGS("Settings", "Nastavení", Icons.Rounded.Settings, Icons.Rounded.Settings),
}

/** The app theme as a user with dynamic colour off sees it, with the pinned clock. */
@Composable
fun ReadmeTheme(dark: Boolean, display: DisplayConfig = DisplayConfig(dynamicColor = false), content: @Composable () -> Unit) {
    FieldTickTheme(
        display = display,
        darkTheme = dark,
        colorScheme = if (dark) FieldTickPalettes.dark else FieldTickPalettes.light,
    ) {
        CompositionLocalProvider(LocalNowWallMs provides ReadmeShots.NOW, content = content)
    }
}

/** Height of the simulated status bar (dp). */
const val STATUS_BAR_DP = 36

/** Height of the simulated gesture-navigation bar (dp). */
const val GESTURE_BAR_DP = 22

/**
 * A phone screen as the app shows it edge-to-edge (`enableEdgeToEdge()` in MainActivity): the
 * screen draws behind a transparent status bar and pads its own content with the status-bar inset
 * (so a top app bar's colour, scrolled or not, continues behind the clock and icons), and the
 * navigation bar with [tab] selected extends behind the gesture handle. Robolectric has no system
 * bars, so the insets are simulated ([SimulatedSystemBars]) and the status icons drawn on top. The
 * composer adds the camera hole and the device frame.
 */
@Composable
fun PhoneScreen(tab: PhoneTab, content: @Composable () -> Unit) {
    val czech = LocalConfiguration.current.locales[0].language == "cs"
    SimulatedSystemBars()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // The content area ends at the navigation bar, so the gesture inset is not its business.
                Box(Modifier.weight(1f).fillMaxWidth().consumeWindowInsets(WindowInsets.navigationBars)) { content() }
                Box(contentAlignment = Alignment.BottomCenter) {
                    // Default insets: the bar pads itself above the gesture handle, in its own colour.
                    ShortNavigationBar {
                        PhoneTab.entries.forEach { t ->
                            val selected = t == tab
                            ShortNavigationBarItem(
                                selected = selected,
                                onClick = {},
                                icon = { Icon(if (selected) t.selectedIcon else t.icon, contentDescription = null) },
                                label = { Text(if (czech) t.cs else t.en) },
                            )
                        }
                    }
                    Box(
                        Modifier.padding(bottom = ((GESTURE_BAR_DP - 4) / 2).dp).width(108.dp).height(4.dp)
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), RoundedCornerShape(2.dp)),
                    )
                }
            }
            StatusBarIcons()
        }
    }
}

/**
 * Gives the composition the window insets of an edge-to-edge phone: a [STATUS_BAR_DP] status bar
 * and a [GESTURE_BAR_DP] gesture bar. The host view's inset listener replaces whatever the
 * (bar-less) Robolectric window dispatches, now and on every later dispatch. Call it anywhere in
 * the composition; screens then see `WindowInsets.statusBars` etc. as on a device.
 */
@Composable
fun SimulatedSystemBars() {
    val view = LocalView.current
    val density = LocalDensity.current
    DisposableEffect(view, density) {
        val host = view.parent as? View ?: view
        val top = with(density) { STATUS_BAR_DP.dp.roundToPx() }
        val bottom = with(density) { GESTURE_BAR_DP.dp.roundToPx() }
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, top, 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, bottom))
            .build()
        ViewCompat.setOnApplyWindowInsetsListener(host) { _, _ ->
            if (host !== view) ViewCompat.dispatchApplyWindowInsets(view, insets)
            if (host !== view) WindowInsetsCompat.CONSUMED else insets
        }
        ViewCompat.requestApplyInsets(host)
        onDispose { ViewCompat.setOnApplyWindowInsetsListener(host, null) }
    }
}

/** Clock and status icons over the transparent status bar; dark on light themes, light on dark (as the system does). */
@Composable
private fun StatusBarIcons() {
    val tint = MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().height(STATUS_BAR_DP.dp).padding(horizontal = 26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(ReadmeShots.STATUS_TIME, color = tint, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        Icon(Icons.Rounded.Wifi, null, Modifier.size(17.dp), tint = tint)
        Icon(Icons.Rounded.SignalCellularAlt, null, Modifier.size(17.dp), tint = tint)
        Icon(Icons.Rounded.BatteryFull, null, Modifier.size(17.dp), tint = tint)
    }
}

/**
 * Renders [content] as a phone screen ([PhoneScreen] in [ReadmeTheme]) and saves it as [name].
 * [scrollDp] scrolls the screen's first vertical scroller before the capture.
 * The test class should run with `@Config(qualifiers = ReadmeShots.PHONE)` (or [ReadmeShots.PHONE_CS]).
 */
fun ComposeContentTestRule.readmePhone(
    name: String,
    tab: PhoneTab,
    dark: Boolean = false,
    locale: Locale = Locale.US,
    settleMs: Long = 2_500,
    display: DisplayConfig = DisplayConfig(dynamicColor = false),
    scrollDp: Int = 0,
    content: @Composable () -> Unit,
) {
    ReadmeShots.pinEnvironment(locale)
    if (dark) RuntimeEnvironment.setQualifiers("+night")
    mainClock.autoAdvance = false
    setContent { ReadmeTheme(dark, display) { PhoneScreen(tab, content) } }
    mainClock.advanceTimeBy(settleMs)
    if (scrollDp != 0) {
        // Exact scroll of the screen's main vertical scroller (a swipe would fling).
        val px = scrollDp * RuntimeEnvironment.getApplication().resources.displayMetrics.density
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst()
            .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, px) }
        mainClock.advanceTimeBy(1_000)
    }
    ReadmeShots.save(onRoot().captureToImage().asAndroidBitmap(), name)
}
