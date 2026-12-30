package app.fieldtick.settings.components

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * Glove mode: larger touch targets and roomier rows. The single definition lives in
 * `:core:designsystem` (the app theme provides it from DisplayConfig.gloveMode); this alias keeps
 * the module's public API.
 */
val LocalGloveMode: ProvidableCompositionLocal<Boolean> = app.fieldtick.designsystem.LocalGloveMode

/** Provides [LocalGloveMode] and raises the minimum interactive size to 56 dp when on. */
@Composable
fun ProvideGloveMode(glove: Boolean, content: @Composable () -> Unit) =
    app.fieldtick.designsystem.ProvideGloveMode(glove, content)

/** High-contrast sunlight scheme: the shared one from `:core:designsystem`. */
fun sunlightColorScheme(): ColorScheme = app.fieldtick.designsystem.sunlightColorScheme()

/**
 * Static theme used by previews and screenshot tests (dynamic colour is wallpaper-dependent and
 * not reproducible). The app uses its own FieldTickTheme; pass [sunlight] to see the
 * high-contrast scheme.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsPreviewTheme(
    dark: Boolean = false,
    sunlight: Boolean = false,
    glove: Boolean = false,
    fontScale: Float? = null,
    content: @Composable () -> Unit,
) {
    val scheme = when {
        sunlight -> sunlightColorScheme()
        dark -> app.fieldtick.designsystem.FieldTickPalettes.dark
        else -> app.fieldtick.designsystem.FieldTickPalettes.light
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides if (fontScale != null) Density(density.density, fontScale) else density,
        ) {
            CompositionLocalProvider(app.fieldtick.designsystem.LocalSunlightMode provides sunlight) {
                ProvideGloveMode(glove) {
                    // Previews and screenshots have no app shell: the theme surface stands in for it (dark must not sit on white).
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background, content = content)
                }
            }
        }
    }
}
