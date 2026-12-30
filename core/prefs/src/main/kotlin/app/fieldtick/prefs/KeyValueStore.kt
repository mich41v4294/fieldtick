package app.fieldtick.prefs

/**
 * A small typed key-value store: the shape every "remember this one setting" site needs, so the sites do not each
 * talk to `SharedPreferences` directly. [SharedPreferencesKeyValueStore] is the production implementation (same files,
 * keys and value types as before), `InMemoryKeyValueStore` (test fixtures of `:core:prefs`) the test fake. Settings that are DataStore-based
 * (`core:data` settings) do not go through this.
 *
 * Semantics follow `SharedPreferences`: a read of a key stored with another type throws `ClassCastException`;
 * [Editor.putString] and [Editor.putStringSet] with `null` remove the key; within one [edit] a [Editor.clear] is applied
 * before the puts.
 */
interface KeyValueStore {
    fun contains(key: String): Boolean
    fun getString(key: String, default: String? = null): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getFloat(key: String, default: Float): Float

    /** The stored set, or [default]; the result is a copy and safe to modify. */
    fun getStringSet(key: String, default: Set<String> = emptySet()): Set<String>

    /** A snapshot of every entry (values are String, Boolean, Int, Long, Float or Set of String). */
    fun all(): Map<String, Any?>

    /**
     * Applies [block] as one batch. Asynchronous by default (`apply()`); with [commit] it is written before returning
     * (for a process that may be killed right after, e.g. a broadcast receiver).
     */
    fun edit(commit: Boolean = false, block: Editor.() -> Unit)

    /**
     * Calls [onChange] with the key after every write or removal of a key (also one made by another [KeyValueStore] over the
     * same file) until the returned handle is closed. Called on the main thread for the `SharedPreferences` implementation.
     */
    fun observe(onChange: (key: String) -> Unit): AutoCloseable

    fun remove(key: String) = edit { remove(key) }
    fun clear(commit: Boolean = false) = edit(commit) { clear() }

    interface Editor {
        fun putString(key: String, value: String?)
        fun putBoolean(key: String, value: Boolean)
        fun putInt(key: String, value: Int)
        fun putLong(key: String, value: Long)
        fun putFloat(key: String, value: Float)
        fun putStringSet(key: String, value: Set<String>?)
        fun remove(key: String)
        fun clear()
    }
}
