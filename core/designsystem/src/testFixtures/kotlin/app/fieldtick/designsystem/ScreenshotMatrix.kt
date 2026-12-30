package app.fieldtick.designsystem

import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import com.github.takahirom.roborazzi.captureRoboImage
import java.util.Locale

/**
 * Renders one composable in every combination of language x font scale x light/dark and writes PNGs under
 * `build/outputs/roborazzi/matrix/` of the calling module (never committed). Use it from a Robolectric test whose
 * `@Config(qualifiers = ScreenshotMatrix.QUALIFIERS)` fixes the 360 dp width:
 *
 * ```
 * ScreenshotMatrix.capture(rule, "empty_state") { FtEmptyState("Nothing here") }
 * ```
 *
 * Images are named `<name>_<lang>_f<scale>_<light|dark>.png`. The strings of the composable follow the language
 * because the matrix swaps the context's locale, so `stringResource` resolves `values-cs` for "cs".
 */
object ScreenshotMatrix {
    /** Robolectric qualifiers: 360 dp wide, tall enough for a scrolling screen. */
    const val QUALIFIERS = "w360dp-h900dp-xhdpi"

    val LANGUAGES = listOf("en", "cs")
    val FONT_SCALES = listOf(1.0f, 1.5f, 2.0f)
    val DARK = listOf(false, true)

    data class Variant(val language: String, val fontScale: Float, val dark: Boolean) {
        val suffix: String get() = "${language}_f${fontScale}_${if (dark) "dark" else "light"}"
    }

    /** Every variant of the matrix, optionally narrowed (a screen that needs only Czech at 2.0 asks for just that). */
    fun variants(
        languages: List<String> = LANGUAGES,
        fontScales: List<Float> = FONT_SCALES,
        dark: List<Boolean> = DARK,
    ): List<Variant> = languages.flatMap { l -> fontScales.flatMap { f -> dark.map { d -> Variant(l, f, d) } } }

    /**
     * Composes [content] once and captures it for every [variants] entry (a rule can call setContent only once, so
     * the variant is a state read by the wrapper). [display] carries glove/sunlight when needed.
     */
    fun capture(
        rule: ComposeContentTestRule,
        name: String,
        variants: List<Variant> = variants(),
        display: DisplayConfig = DisplayConfig(dynamicColor = false),
        content: @Composable () -> Unit,
    ) {
        var current by mutableStateOf(variants.first())
        rule.setContent {
            val v = current
            val base = LocalContext.current
            val config = Configuration(LocalConfiguration.current).apply {
                setLocale(Locale.forLanguageTag(v.language))
                fontScale = v.fontScale
            }
            val localized = base.createConfigurationContext(config)
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
                LocalDensity provides Density(density.density, v.fontScale),
            ) {
                val d = display.copy(appearance = if (v.dark) AppearanceMode.DARK else AppearanceMode.LIGHT)
                FieldTickTheme(display = d, darkTheme = v.dark) {
                    // The app draws every screen on the theme surface; without it a dark fixture would sit on the white test window.
                    Surface(color = MaterialTheme.colorScheme.background, content = content)
                }
            }
        }
        variants.forEach { v ->
            current = v
            rule.waitForIdle()
            rule.onRoot().captureRoboImage("build/outputs/roborazzi/matrix/${name}_${v.suffix}.png")
        }
    }
}
