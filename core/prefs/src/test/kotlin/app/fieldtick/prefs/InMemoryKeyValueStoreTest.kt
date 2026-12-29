package app.fieldtick.prefs

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class InMemoryKeyValueStoreTest : KeyValueStoreContract() {
    override fun newStore(): KeyValueStore = InMemoryKeyValueStore()

    @Test fun `initial entries are readable`() {
        val s = InMemoryKeyValueStore(mapOf("a" to 1, "b" to "x", "gone" to null))
        assertThat(s.getInt("a", 0)).isEqualTo(1)
        assertThat(s.getString("b")).isEqualTo("x")
        assertThat(s.contains("gone")).isFalse()
    }
}
