package app.fieldtick.car

/**
 * True while the phone car screen is the visible activity. The alarm notifier reads it: the car screen shows alerts on
 * screen itself, so the app's own heads-up (which would cover Close/Mute) is replaced by sound and vibration only.
 */
object CarModeForeground {
    @Volatile var active: Boolean = false
}
