package app.fieldtick.sessions.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import app.fieldtick.designsystem.FieldTickPalettes
import app.fieldtick.designsystem.FieldTickTheme
import app.fieldtick.designsystem.sunlightColorScheme
import app.fieldtick.model.DisplayConfig
import java.time.ZoneId

/*
 * Palettes, the sunlight scheme and `LocalSunlightMode` are the shared ones from `:core:designsystem`
 * (`FieldTickTheme` provides `LocalSunlightMode` from the display settings, so the app needs no extra provider).
 */

/** Time zone used for all displayed times (tests pin it; the app leaves the system default). */
val LocalDisplayZone = staticCompositionLocalOf<ZoneId> { ZoneId.systemDefault() }

/** Theme used by previews and screenshot tests: [FieldTickTheme] with the static brand palette (no dynamic colour). */
@Composable
fun SessionsPreviewTheme(dark: Boolean = false, sunlight: Boolean = false, content: @Composable () -> Unit) {
    FieldTickTheme(
        display = DisplayConfig(sunlightMode = sunlight, dynamicColor = false),
        darkTheme = dark && !sunlight,
        colorScheme = when {
            sunlight -> sunlightColorScheme()
            dark -> FieldTickPalettes.dark
            else -> FieldTickPalettes.light
        },
        content = content,
    )
}
