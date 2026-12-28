package app.fieldtick.ui.car

import app.fieldtick.designsystem.resolveDarkTheme
import app.fieldtick.model.AppearanceMode
import app.fieldtick.model.DisplayConfig
import app.fieldtick.prefs.CarTheme

/**
 * The display settings the car screen is themed with. An explicit car theme beats the app's appearance: a phone set to
 * a forced light app theme must still be able to drive at night in dark. Dark also drops sunlight mode, whose
 * high-contrast scheme is always light (white).
 */
internal fun carDisplayConfig(theme: CarTheme, display: DisplayConfig): DisplayConfig = when (theme) {
    CarTheme.AUTO -> display
    CarTheme.DARK -> display.copy(appearance = AppearanceMode.DARK, sunlightMode = false)
    CarTheme.LIGHT -> display.copy(appearance = AppearanceMode.LIGHT)
}

/** Whether the car screen is dark for [theme] (sunlight mode is always light), given the system dark mode. */
internal fun carShowsDark(theme: CarTheme, display: DisplayConfig, systemDark: Boolean): Boolean {
    val d = carDisplayConfig(theme, display)
    return !d.sunlightMode && resolveDarkTheme(d, systemDark)
}
