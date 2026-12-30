package app.fieldtick.widget

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.KeyValueStore
import android.content.Context

/**
 * The one place the survey's home-screen picture lives ([WidgetSnapshot] as JSON in a private SharedPreferences file).
 * Written by the foreground service, read by the widget and the Quick Settings tiles — in the same process, so a
 * tile can follow changes with a listener and nothing needs the survey engine.
 */
class WidgetStore(context: Context) {
    private val prefs: KeyValueStore = SharedPreferencesKeyValueStore.open(context, PrefsFiles.WIDGET_STATE)

    fun read(): WidgetSnapshot = WidgetSnapshot.decode(prefs.getString(KEY, null)) ?: WidgetSnapshot.IDLE

    fun write(snapshot: WidgetSnapshot) {
        prefs.edit { putString(KEY, snapshot.encode()) }
    }

    /** Calls [onChange] on every write until the returned handle is closed. */
    fun observe(onChange: () -> Unit): AutoCloseable {
        return prefs.observe { key -> if (key == KEY) onChange() }
    }

    companion object {
        private const val KEY = "snapshot"
    }
}
