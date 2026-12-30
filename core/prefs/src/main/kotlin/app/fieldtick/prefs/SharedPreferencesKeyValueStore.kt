package app.fieldtick.prefs

import android.content.Context
import android.content.SharedPreferences

/** [KeyValueStore] over one `SharedPreferences` file; nothing about the file's contents changes. */
class SharedPreferencesKeyValueStore(private val sp: SharedPreferences) : KeyValueStore {
    override fun contains(key: String) = sp.contains(key)
    override fun getString(key: String, default: String?): String? = sp.getString(key, default)
    override fun getBoolean(key: String, default: Boolean) = sp.getBoolean(key, default)
    override fun getInt(key: String, default: Int) = sp.getInt(key, default)
    override fun getLong(key: String, default: Long) = sp.getLong(key, default)
    override fun getFloat(key: String, default: Float) = sp.getFloat(key, default)
    override fun getStringSet(key: String, default: Set<String>): Set<String> =
        sp.getStringSet(key, null)?.toSet() ?: default

    override fun all(): Map<String, Any?> = sp.all

    override fun edit(commit: Boolean, block: KeyValueStore.Editor.() -> Unit) {
        val e = sp.edit()
        EditorAdapter(e).block()
        if (commit) e.commit() else e.apply()
    }

    override fun observe(onChange: (key: String) -> Unit): AutoCloseable {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key != null) onChange(key) }
        sp.registerOnSharedPreferenceChangeListener(listener)
        return AutoCloseable { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private class EditorAdapter(private val e: SharedPreferences.Editor) : KeyValueStore.Editor {
        override fun putString(key: String, value: String?) { e.putString(key, value) }
        override fun putBoolean(key: String, value: Boolean) { e.putBoolean(key, value) }
        override fun putInt(key: String, value: Int) { e.putInt(key, value) }
        override fun putLong(key: String, value: Long) { e.putLong(key, value) }
        override fun putFloat(key: String, value: Float) { e.putFloat(key, value) }
        override fun putStringSet(key: String, value: Set<String>?) { e.putStringSet(key, value?.toSet()) }
        override fun remove(key: String) { e.remove(key) }
        override fun clear() { e.clear() }
    }

    companion object {
        /** The store for one registered file, in app-private storage ([PrefsFiles]). */
        fun open(context: Context, file: PrefsFile): KeyValueStore =
            SharedPreferencesKeyValueStore(context.applicationContext.getSharedPreferences(file.name, Context.MODE_PRIVATE))
    }
}
