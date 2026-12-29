package app.fieldtick.prefs

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SharedPreferencesKeyValueStoreTest : KeyValueStoreContract() {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private var n = 0

    override fun newStore(): KeyValueStore = SharedPreferencesKeyValueStore.open(ctx, PrefsFile("kv-test-${n++}"))

    @Test fun `open uses the registered file name and shares the file with plain SharedPreferences`() {
        val file = PrefsFile("kv-compat")
        val store = SharedPreferencesKeyValueStore.open(ctx, file)
        store.edit(commit = true) { putString("k", "v"); putLong("n", 5L) }
        val raw = ctx.getSharedPreferences(file.name, Context.MODE_PRIVATE)
        assertThat(raw.getString("k", null)).isEqualTo("v")
        assertThat(raw.getLong("n", 0)).isEqualTo(5L)
        raw.edit().putBoolean("b", true).commit()
        assertThat(store.getBoolean("b", false)).isTrue()
    }
}
