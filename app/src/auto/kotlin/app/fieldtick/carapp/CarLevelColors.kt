package app.fieldtick.carapp

import androidx.car.app.model.CarColor
import app.fieldtick.model.AlarmLevel

/**
 * How an alarm level is coloured on the Android Auto templates. The Car App Library only accepts its own `CarColor`
 * constants (DEFAULT, PRIMARY, SECONDARY, RED, GREEN, BLUE, YELLOW) and the car host maps them to its own palette, so the
 * phone's five exact level colours ([app.fieldtick.model.LevelPalette]) cannot be used here. The nearest constants by hue:
 *
 *  - NONE (green): no colour, the default text. Calm is the absence of a signal, and the row says "Normal" in words.
 *  - NOTICE (amber) and WARNING (orange): YELLOW. Both collapse into one colour; the words ("Elevated", "High") tell them apart.
 *  - DANGER (red) and CONNECTION_LOST (purple): RED. The library has no purple; BLUE reads as "information", which would
 *    understate a lost detector, so it shares the alarm red and the words ("Danger", "Connection lost") tell them apart.
 *
 * Colour is therefore only a hint on the car: every level is also spelled out in the row text (`CarTemplates.levelText`).
 * `CarLevelColorsTest` keeps this table and that rule in step.
 */
internal object CarLevelColors {
    /** The `CarColor` for [level], or null for "no colour" (NONE). */
    fun carColorOf(level: AlarmLevel): CarColor? = when (level) {
        AlarmLevel.NONE -> null
        AlarmLevel.NOTICE, AlarmLevel.WARNING -> CarColor.YELLOW
        AlarmLevel.DANGER, AlarmLevel.CONNECTION_LOST -> CarColor.RED
    }
}
