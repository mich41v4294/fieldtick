package app.fieldtick.sessions.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import java.time.ZoneId

/** Time zone used for all displayed times (tests pin it; the app leaves the system default). */
val LocalDisplayZone = staticCompositionLocalOf<ZoneId> { ZoneId.systemDefault() }

/** True when the caller's theme is the high-contrast sunlight scheme (charts draw thicker lines). */
val LocalSunlightMode = staticCompositionLocalOf { false }

/**
 * Static FieldTick palettes (moss green). Used for previews/screenshots and as the non-dynamic
 * fallback; the app normally applies `FieldTickTheme` (dynamic colour) from `:core:designsystem`.
 * TODO(integration): move these and [sunlightColorScheme] into `:core:designsystem`.
 */
object FieldTickPalettes {
    val light: ColorScheme = lightColorScheme(
        primary = Color(0xFF3B6939), onPrimary = Color.White,
        primaryContainer = Color(0xFFBCF0B4), onPrimaryContainer = Color(0xFF002204),
        secondary = Color(0xFF52634F), onSecondary = Color.White,
        secondaryContainer = Color(0xFFD5E8CF), onSecondaryContainer = Color(0xFF101F10),
        tertiary = Color(0xFF38656A), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFBCEBF0), onTertiaryContainer = Color(0xFF002023),
        error = Color(0xFFBA1A1A), errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
        background = Color(0xFFF7FBF1), onBackground = Color(0xFF191D17),
        surface = Color(0xFFF7FBF1), onSurface = Color(0xFF191D17),
        surfaceVariant = Color(0xFFDEE5D8), onSurfaceVariant = Color(0xFF424940),
        outline = Color(0xFF72796F), outlineVariant = Color(0xFFC2C9BD),
        surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF1F5EC),
        surfaceContainer = Color(0xFFEBEFE6), surfaceContainerHigh = Color(0xFFE6E9E0),
        surfaceContainerHighest = Color(0xFFE0E4DB),
        inverseSurface = Color(0xFF2D322B), inverseOnSurface = Color(0xFFEEF2E9), inversePrimary = Color(0xFFA1D39A),
    )

    val dark: ColorScheme = darkColorScheme(
        primary = Color(0xFFA1D39A), onPrimary = Color(0xFF0A390F),
        primaryContainer = Color(0xFF235024), onPrimaryContainer = Color(0xFFBCF0B4),
        secondary = Color(0xFFB9CCB4), onSecondary = Color(0xFF253423),
        secondaryContainer = Color(0xFF3A4B39), onSecondaryContainer = Color(0xFFD5E8CF),
        tertiary = Color(0xFFA0CFD4), onTertiary = Color(0xFF00363B),
        tertiaryContainer = Color(0xFF1F4D52), onTertiaryContainer = Color(0xFFBCEBF0),
        error = Color(0xFFFFB4AB), errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF10140F), onBackground = Color(0xFFE0E4DB),
        surface = Color(0xFF10140F), onSurface = Color(0xFFE0E4DB),
        surfaceVariant = Color(0xFF424940), onSurfaceVariant = Color(0xFFC2C9BD),
        outline = Color(0xFF8C9388), outlineVariant = Color(0xFF424940),
        surfaceContainerLowest = Color(0xFF0B0F0A), surfaceContainerLow = Color(0xFF191D17),
        surfaceContainer = Color(0xFF1D211B), surfaceContainerHigh = Color(0xFF272B25),
        surfaceContainerHighest = Color(0xFF323630),
        inverseSurface = Color(0xFFE0E4DB), inverseOnSurface = Color(0xFF2D322B), inversePrimary = Color(0xFF3B6939),
    )
}

/**
 * High-contrast scheme for bright sunlight: pure white surfaces, black text and outlines, saturated
 * primary. Level colours are unchanged (they are fixed and semantic).
 */
fun sunlightColorScheme(): ColorScheme = lightColorScheme(
    primary = Color(0xFF0B3D0E), onPrimary = Color.White,
    primaryContainer = Color(0xFF0B3D0E), onPrimaryContainer = Color.White,
    secondary = Color(0xFF1B2A1A), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE8D8), onSecondaryContainer = Color.Black,
    tertiary = Color(0xFF00363B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCDEFF2), onTertiaryContainer = Color.Black,
    background = Color.White, onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black,
    surfaceVariant = Color(0xFFEDEDED), onSurfaceVariant = Color(0xFF111111),
    outline = Color.Black, outlineVariant = Color(0xFF444444),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF1F1F1),
    surfaceContainer = Color(0xFFEAEAEA), surfaceContainerHigh = Color(0xFFE2E2E2),
    surfaceContainerHighest = Color(0xFFD8D8D8),
)

/** Theme used by previews and screenshot tests (static palette, expressive motion). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SessionsPreviewTheme(dark: Boolean = false, sunlight: Boolean = false, content: @Composable () -> Unit) {
    val scheme = when {
        sunlight -> sunlightColorScheme()
        dark -> FieldTickPalettes.dark
        else -> FieldTickPalettes.light
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive()) {
        androidx.compose.runtime.CompositionLocalProvider(LocalSunlightMode provides sunlight, content = content)
    }
}
