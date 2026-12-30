package app.fieldtick.prefs

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/** The behaviour every [KeyValueStore] must have; the Android implementation and the fake both run it. */
abstract class KeyValueStoreContract {
    protected abstract fun newStore(): KeyValueStore

    @Test fun `reads return the default for a missing key`() {
        val s = newStore()
        assertThat(s.getString("a")).isNull()
        assertThat(s.getString("a", "d")).isEqualTo("d")
        assertThat(s.getBoolean("b", true)).isTrue()
        assertThat(s.getInt("i", 7)).isEqualTo(7)
        assertThat(s.getLong("l", 8L)).isEqualTo(8L)
        assertThat(s.getFloat("f", 1.5f)).isEqualTo(1.5f)
        assertThat(s.getStringSet("set")).isEmpty()
        assertThat(s.getStringSet("set", setOf("x"))).containsExactly("x")
        assertThat(s.contains("a")).isFalse()
    }

    @Test fun `typed values round trip`() {
        val s = newStore()
        s.edit {
            putString("s", "v"); putBoolean("b", true); putInt("i", 3); putLong("l", 1L shl 40)
            putFloat("f", 2.5f); putStringSet("set", setOf("a", "b"))
        }
        assertThat(s.getString("s")).isEqualTo("v")
        assertThat(s.getBoolean("b", false)).isTrue()
        assertThat(s.getInt("i", 0)).isEqualTo(3)
        assertThat(s.getLong("l", 0)).isEqualTo(1L shl 40)
        assertThat(s.getFloat("f", 0f)).isEqualTo(2.5f)
        assertThat(s.getStringSet("set")).containsExactly("a", "b")
        assertThat(s.all().keys).containsExactly("s", "b", "i", "l", "f", "set")
    }

    @Test fun `null string and remove delete a key`() {
        val s = newStore()
        s.edit { putString("a", "1"); putString("b", "2"); putStringSet("c", setOf("x")) }
        s.edit { putString("a", null); remove("b"); putStringSet("c", null) }
        assertThat(s.all()).isEmpty()
        s.edit { putInt("k", 1) }
        s.remove("k")
        assertThat(s.contains("k")).isFalse()
    }

    @Test fun `clear inside an edit applies before the puts`() {
        val s = newStore()
        s.edit { putString("old", "1") }
        s.edit { putString("new", "2"); clear() }
        assertThat(s.all().keys).containsExactly("new")
        s.clear(commit = true)
        assertThat(s.all()).isEmpty()
    }

    @Test fun `a stored set is a copy of the one passed in`() {
        val s = newStore()
        val source = mutableSetOf("a")
        s.edit { putStringSet("set", source) }
        source += "b"
        assertThat(s.getStringSet("set")).containsExactly("a")
    }

    @Test fun `observe reports written keys until closed`() {
        val s = newStore()
        val seen = mutableListOf<String>()
        val handle = s.observe { seen += it }
        s.edit { putString("a", "1") }
        assertThat(seen).containsExactly("a")
        handle.close()
        s.edit { putString("b", "2") }
        assertThat(seen).containsExactly("a")
    }

    @Test fun `reading another type throws like SharedPreferences`() {
        val s = newStore()
        s.edit { putString("k", "text") }
        assertThrows(ClassCastException::class.java) { s.getInt("k", 0) }
    }
}
