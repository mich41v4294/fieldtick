package app.fieldtick.wear

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.fieldtick.wear.logic.SparkWindow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Small watch-local preferences (the phone owns the real settings). */
class WatchPrefs private constructor(private val sp: SharedPreferences) {
    private val _heroCps = MutableStateFlow(sp.getBoolean(KEY_HERO_CPS, false))
    /** LIVE hero shows cps instead of µSv/h (PLAN §15.1: µSv/h first, switchable). */
    val heroCps: StateFlow<Boolean> = _heroCps.asStateFlow()

    private val _hapticGeiger = MutableStateFlow(sp.getBoolean(KEY_HAPTIC_GEIGER, false))
    val hapticGeiger: StateFlow<Boolean> = _hapticGeiger.asStateFlow()

    private val _sparkWindow = MutableStateFlow(SparkWindow.fromOrdinal(sp.getInt(KEY_SPARK_WINDOW, SparkWindow.DEFAULT.ordinal)))
    val sparkWindow: StateFlow<SparkWindow> = _sparkWindow.asStateFlow()

    fun setHeroCps(v: Boolean) { _heroCps.value = v; sp.edit { putBoolean(KEY_HERO_CPS, v) } }
    fun setHapticGeiger(v: Boolean) { _hapticGeiger.value = v; sp.edit { putBoolean(KEY_HAPTIC_GEIGER, v) } }
    fun setSparkWindow(v: SparkWindow) { _sparkWindow.value = v; sp.edit { putInt(KEY_SPARK_WINDOW, v.ordinal) } }

    var alarmHistory: String?
        get() = sp.getString(KEY_ALARM_HISTORY, null)
        set(v) = sp.edit { putString(KEY_ALARM_HISTORY, v) }

    companion object {
        private const val KEY_HERO_CPS = "hero_cps"
        private const val KEY_HAPTIC_GEIGER = "haptic_geiger"
        private const val KEY_SPARK_WINDOW = "spark_window"
        private const val KEY_ALARM_HISTORY = "alarm_history"

        @Volatile private var instance: WatchPrefs? = null

        fun get(context: Context): WatchPrefs = instance ?: synchronized(this) {
            instance ?: WatchPrefs(
                context.applicationContext.getSharedPreferences("watch_prefs", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}
