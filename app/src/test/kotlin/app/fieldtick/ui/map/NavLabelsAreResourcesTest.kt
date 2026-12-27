package app.fieldtick.ui.map

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale
import app.fieldtick.R as AppR
import app.fieldtick.map.R as MapR

/**
 * "Navigate to" kinds, their default names and subtitles must come from string resources (en, cs, sk), never from literals in code,
 * and the direction line must not break in the middle of a "label value" pair or start a line with the separator.
 */
@RunWith(RobolectricTestRunner::class)
class NavLabelsAreResourcesTest {
    private fun ctx(tag: String): Context {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val cfg = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        return base.createConfigurationContext(cfg)
    }

    private val labelIds = listOf(
        AppR.string.ft_nav_name_map_point, AppR.string.ft_nav_sub_waypoint, AppR.string.ft_nav_sub_find,
        AppR.string.ft_nav_sub_member, AppR.string.ft_nav_sub_revisit_spot_untimed, AppR.string.ft_detector_last_seen,
    )

    @Test fun everyNavigateLabelExistsAndIsTranslated() {
        val en = ctx("en")
        for (tag in listOf("cs", "sk")) {
            val loc = ctx(tag)
            for (id in labelIds) {
                val name = en.resources.getResourceEntryName(id)
                assertThat(loc.getString(id)).isNotEmpty()
                assertThat(loc.getString(id)).isNotEqualTo(en.getString(id))
                assertThat(name).isNotEmpty()
            }
            assertThat(loc.getString(AppR.string.ft_nav_sub_revisit_spot, "14:32")).contains("14:32")
        }
    }

    @Test fun mapRouteMapsEveryKindToAResourceNotALiteral() {
        val src = File("src/main/kotlin/app/fieldtick/ui/map/MapRoute.kt").readText()
        for (kind in listOf("WAYPOINT" to "ft_nav_sub_waypoint", "FIND" to "ft_nav_sub_find", "MEMBER" to "ft_nav_sub_member")) {
            assertThat(src).contains("NavKind.${kind.first} -> stringResource(R.string.${kind.second})")
        }
        assertThat(src).contains("R.string.ft_nav_name_map_point")
        // A long-pressed map point is already named "Point on the map": its subtitle is the coordinates, not the same words again.
        assertThat(src).contains("NavKind.MAP_POINT -> app.fieldtick.geosearch.LocationLinks.decimal(target.lat, target.lon)")
        assertThat(src).doesNotContain("ft_nav_sub_map_point")
        assertThat(File("src/main/kotlin/app/fieldtick/ui/live/LiveRoute.kt").readText()).contains("R.string.ft_detector_last_seen")
    }

    @Test fun directionLinesKeepPairsTogether() {
        val nbsp = '\u00A0'
        for (tag in listOf("en", "cs", "sk")) {
            val c = ctx(tag)
            for (id in listOf(MapR.string.nav_turn_line, MapR.string.nav_weak_gps, MapR.string.nav_head)) {
                val s = c.getString(id)
                // The separator is glued to what comes before it, so it can never start a line.
                assertThat(s).contains("$nbsp·")
                assertThat(s).doesNotContain(" ·")
            }
            val right = c.getString(MapR.string.nav_turn_right, 21)
            assertThat(right).doesNotContain(" ")
            assertThat(right).contains("$nbsp")
            assertThat(c.getString(MapR.string.nav_turn_line, "X", "NE", 41)).contains("NE${nbsp}41°")
        }
    }
}
