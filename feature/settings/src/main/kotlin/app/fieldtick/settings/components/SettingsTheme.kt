package app.fieldtick.settings.components

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/**
 * Glove mode: larger touch targets and roomier rows. Settings screens provide it from
 * [app.fieldtick.model.DisplayConfig.gloveMode]; the host should provide it around the other
 * screens (device, diagnostics, onboarding) with [ProvideGloveMode].
 */
val LocalGloveMode = staticCompositionLocalOf { false }

/** Provides [LocalGloveMode] and raises the minimum interactive size to 56 dp when on. */
@Composable
fun ProvideGloveMode(glove: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalGloveMode provides glove,
        LocalMinimumInteractiveComponentSize provides if (glove) 56.dp else 48.dp,
        content = content,
    )
}

/**
 * High-contrast light scheme for direct sunlight: pure white surfaces, near-black text, dark
 * saturated accents and strong outlines. Candidate for :core:designsystem.
 */
fun sunlightColorScheme(): ColorScheme = lightColorScheme(
    primary = Color(0xFF00296B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF00296B),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFF1B1B1F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF1B1B1F),
    onSecondaryContainer = Color.White,
    tertiary = Color(0xFF5A0F00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBD1),
    onTertiaryContainer = Color(0xFF000000),
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFE6E6E6),
    onSurfaceVariant = Color(0xFF111111),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF4F4F4),
    surfaceContainer = Color(0xFFEDEDED),
    surfaceContainerHigh = Color(0xFFE6E6E6),
    surfaceContainerHighest = Color(0xFFDDDDDD),
    outline = Color(0xFF000000),
    outlineVariant = Color(0xFF444444),
    error = Color(0xFF8C0009),
    onError = Color.White,
    errorContainer = Color(0xFF8C0009),
    onErrorContainer = Color.White,
)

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
        dark -> darkColorScheme()
        else -> expressiveLightColorScheme()
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides if (fontScale != null) Density(density.density, fontScale) else density,
        ) {
            ProvideGloveMode(glove, content)
        }
    }
}
