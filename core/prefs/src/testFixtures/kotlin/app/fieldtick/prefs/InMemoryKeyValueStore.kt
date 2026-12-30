package app.fieldtick.prefs

/** In-memory [KeyValueStore] for tests (and previews): same type and null semantics as `SharedPreferences`, no disk, no Android. */
class InMemoryKeyValueStore(initial: Map<String, Any?> = emptyMap()) : KeyValueStore {
    private val lock = Any()
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()
    private val data = HashMap<String, Any>().apply { initial.forEach { (k, v) -> if (v != null) put(k, v) } }

    override fun contains(key: String) = synchronized(lock) { key in data }
    override fun getString(key: String, default: String?): String? = read(key, default)
    override fun getBoolean(key: String, default: Boolean): Boolean = read(key, default)
    override fun getInt(key: String, default: Int): Int = read(key, default)
    override fun getLong(key: String, default: Long): Long = read(key, default)
    override fun getFloat(key: String, default: Float): Float = read(key, default)

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, default: Set<String>): Set<String> =
        (synchronized(lock) { data[key] } as Set<String>?)?.toSet() ?: default

    override fun all(): Map<String, Any?> = synchronized(lock) { HashMap(data) }

    override fun edit(commit: Boolean, block: KeyValueStore.Editor.() -> Unit) {
        val staged = StagedEditor().apply(block)
        val changed = LinkedHashSet<String>()
        synchronized(lock) {
            if (staged.cleared) { changed += data.keys; data.clear() }
            staged.ops.forEach { (k, v) -> changed += k; if (v == null) data.remove(k) else data[k] = v }
        }
        for (key in changed) for (l in listeners) l(key)
    }

    override fun observe(onChange: (key: String) -> Unit): AutoCloseable {
        listeners += onChange
        return AutoCloseable { listeners -= onChange }
    }

    /** A value stored with another type throws `ClassCastException`, like `SharedPreferences`. */
    private inline fun <reified T> read(key: String, default: T): T {
        val v = synchronized(lock) { data[key] } ?: return default
        return v as T
    }

    private class StagedEditor : KeyValueStore.Editor {
        var cleared = false
        val ops = ArrayList<Pair<String, Any?>>()
        override fun putString(key: String, value: String?) { ops += key to value }
        override fun putBoolean(key: String, value: Boolean) { ops += key to value }
        override fun putInt(key: String, value: Int) { ops += key to value }
        override fun putLong(key: String, value: Long) { ops += key to value }
        override fun putFloat(key: String, value: Float) { ops += key to value }
        override fun putStringSet(key: String, value: Set<String>?) { ops += key to value?.toSet() }
        override fun remove(key: String) { ops += key to null }
        override fun clear() { cleared = true }
    }
}
