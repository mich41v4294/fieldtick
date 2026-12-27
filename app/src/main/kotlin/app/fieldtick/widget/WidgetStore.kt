package app.fieldtick.widget

import android.content.Context
import android.content.SharedPreferences

/**
 * The one place the survey's home-screen picture lives ([WidgetSnapshot] as JSON in a private SharedPreferences file).
 * Written by the foreground service, read by the widget and the Quick Settings tiles — in the same process, so a
 * tile can follow changes with a listener and nothing needs the survey engine.
 */
class WidgetStore(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun read(): WidgetSnapshot = WidgetSnapshot.decode(prefs.getString(KEY, null)) ?: WidgetSnapshot.IDLE

    fun write(snapshot: WidgetSnapshot) {
        prefs.edit().putString(KEY, snapshot.encode()).apply()
    }

    /** Calls [onChange] on every write until the returned handle is closed. */
    fun observe(onChange: () -> Unit): AutoCloseable {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == KEY) onChange() }
        prefs.registerOnSharedPreferenceChangeListener(l)
        return AutoCloseable { prefs.unregisterOnSharedPreferenceChangeListener(l) }
    }

    companion object {
        const val FILE = "widget_state"
        private const val KEY = "snapshot"
    }
}
