package app.fieldtick.designsystem

import android.content.res.Configuration
import com.google.common.truth.Truth.assertThat
import java.util.Locale
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Plural forms and the no-break space of the shared texts, in English, Czech and Slovak. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FtRelativeAgePluralsTest {
    private fun res(tag: String) = RuntimeEnvironment.getApplication().let { c ->
        val cfg = Configuration(c.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        c.createConfigurationContext(cfg).resources
    }

    private fun text(tag: String, age: FtAge): String {
        val r = res(tag)
        return when (age) {
            FtAge.Now -> r.getString(R.string.ft_ds_ago_now)
            is FtAge.Minutes -> r.getQuantityString(R.plurals.ft_ds_ago_min, age.n, age.n)
            is FtAge.Hours -> r.getQuantityString(R.plurals.ft_ds_ago_h, age.n, age.n)
            is FtAge.Days -> r.getQuantityString(R.plurals.ft_ds_ago_d, age.n, age.n)
        }
    }

    @Test fun english() {
        assertThat(text("en", FtAge.Now)).isEqualTo("just now")
        assertThat(text("en", FtAge.Minutes(5))).isEqualTo("5\u00A0min ago")
        assertThat(text("en", FtAge.Hours(3))).isEqualTo("3\u00A0h ago")
        assertThat(text("en", FtAge.Days(1))).isEqualTo("1\u00A0day ago")
        assertThat(text("en", FtAge.Days(2))).isEqualTo("2\u00A0days ago")
    }

    @Test fun czechDayForms() {
        assertThat(text("cs", FtAge.Now)).isEqualTo("právě teď")
        assertThat(text("cs", FtAge.Minutes(12))).isEqualTo("před 12\u00A0min")
        assertThat(text("cs", FtAge.Hours(3))).isEqualTo("před 3\u00A0h")
        assertThat(text("cs", FtAge.Days(1))).isEqualTo("před 1\u00A0dnem")
        assertThat(text("cs", FtAge.Days(2))).isEqualTo("před 2\u00A0dny")
        assertThat(text("cs", FtAge.Days(4))).isEqualTo("před 4\u00A0dny")
        assertThat(text("cs", FtAge.Days(5))).isEqualTo("před 5\u00A0dny")
        assertThat(text("cs", FtAge.Days(21))).isEqualTo("před 21\u00A0dny")
    }

    @Test fun slovakDayForms() {
        assertThat(text("sk", FtAge.Now)).isEqualTo("práve teraz")
        assertThat(text("sk", FtAge.Minutes(12))).isEqualTo("pred 12\u00A0min")
        assertThat(text("sk", FtAge.Hours(3))).isEqualTo("pred 3\u00A0h")
        assertThat(text("sk", FtAge.Days(1))).isEqualTo("pred 1\u00A0dňom")
        assertThat(text("sk", FtAge.Days(2))).isEqualTo("pred 2\u00A0dňami")
        assertThat(text("sk", FtAge.Days(4))).isEqualTo("pred 4\u00A0dňami")
        assertThat(text("sk", FtAge.Days(5))).isEqualTo("pred 5\u00A0dňami")
    }
}
