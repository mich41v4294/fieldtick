package app.fieldtick.ui.map.layers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.HistoricImagery
import app.fieldtick.map.MapViewport
import app.fieldtick.prefs.UiPrefs
import app.fieldtick.prefs.UiPrefsStore
import com.google.common.truth.Truth.assertThat
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The layers sheet and the map control are built from one prefs value, so they cannot disagree; and the choice persists. */
class HistoricControlsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun view(lat: Double, lon: Double) = MapViewport(GeoBounds(lat - 0.05, lon - 0.05, lat + 0.05, lon + 0.05), 12.0, app.fieldtick.geo.GeoPoint(lat, lon), 0.0)
    private val prague = view(50.08, 14.42)
    private val madrid = view(40.4, -3.7)

    /** A tiny in-memory prefs holder standing in for the settings store. */
    private class Holder(var prefs: MapLayerPrefs = MapLayerPrefs()) {
        val update: ((MapLayerPrefs) -> MapLayerPrefs) -> Unit = { prefs = it(prefs) }
    }

    private fun controls(h: Holder, v: MapViewport?) = HistoricControls.of(h.prefs, v, h.update, {})

    @Test fun `the sheet and the map control share one state`() {
        val h = Holder()
        val sheet = controls(h, prague)
        assertThat(sheet.enabled).isFalse()
        sheet.onEnabled(true)
        val epoch = controls(h, prague).available.first { it.id == "cuzk-2000" }
        sheet.onSelect(epoch)
        // The map control, built afterwards from the same prefs, sees the switch and the epoch.
        val mapControl = controls(h, prague)
        assertThat(mapControl.enabled).isTrue()
        assertThat(mapControl.effective?.id).isEqualTo("cuzk-2000")
        assertThat(mapControl.showOnMap).isTrue()
        // Changing the year on the map updates what the sheet shows.
        mapControl.onSelect(mapControl.available.first { it.id == "cuzk-2004" })
        assertThat(controls(h, prague).effective?.id).isEqualTo("cuzk-2004")
        // Dismissing the map control switches the layer off for both.
        mapControl.onEnabled(false)
        assertThat(controls(h, prague).enabled).isFalse()
        assertThat(controls(h, prague).showOnMap).isFalse()
    }

    @Test fun `only epochs of the view are offered and an empty view has none to show`() {
        val h = Holder(MapLayerPrefs(historic = true, historicEpoch = "cuzk-2000"))
        val here = controls(h, prague)
        assertThat(here.available.map { it.id }).contains("cuzk-current")
        assertThat(here.available.map { it.id }).doesNotContain("cuzk-2002")
        val away = controls(h, madrid)
        assertThat(away.available).isEmpty()
        assertThat(away.effective).isNull()
        assertThat(away.showOnMap).isFalse()
    }

    @Test fun `a year without imagery in view falls back to the nearest and keeps the choice`() {
        // 2009 covers only the east (16.0 to 19.0): in Prague the nearest year is shown, the choice stays 2009.
        val h = Holder(MapLayerPrefs(historic = true, historicEpoch = "cuzk-2009"))
        val c = controls(h, prague)
        assertThat(c.fellBack).isTrue()
        assertThat(c.effective?.id).isNotEqualTo("cuzk-2009")
        assertThat(h.prefs.historicEpoch).isEqualTo("cuzk-2009")
        assertThat(controls(h, view(49.2, 17.0)).effective?.id).isEqualTo("cuzk-2009")
    }

    @Test fun `a year probed empty in the view leaves the timeline and the choice falls back and survives`() {
        val h = Holder(MapLayerPrefs(historic = true, historicEpoch = "cuzk-2000"))
        val c = HistoricControls.of(h.prefs, prague, h.update, {}, noData = setOf("cuzk-2000"))
        assertThat(c.available.map { it.id }).doesNotContain("cuzk-2000")
        assertThat(c.effective?.id).isIn(listOf("cuzk-1999", "cuzk-2001"))
        assertThat(c.fellBack).isTrue()
        assertThat(h.prefs.historicEpoch).isEqualTo("cuzk-2000")
        // Panning back (no empty year any more) restores the choice.
        assertThat(controls(h, prague).effective?.id).isEqualTo("cuzk-2000")
    }

    private val prague10 = MapViewport(GeoBounds(49.7, 14.0, 50.4, 14.9), 10.0, app.fieldtick.geo.GeoPoint(50.08, 14.42), 0.0)

    @Test fun `from a distance the timeline lists periods, selects the one holding the chosen year and stores a year`() {
        val h = Holder(MapLayerPrefs(historic = true, historicEpoch = "cuzk-2004"))
        val c = controls(h, prague10)
        assertThat(c.available.map { it.yearLabel }).contains("2003\u20132005")
        assertThat(c.available.none { it.id == "cuzk-2004" }).isTrue()
        assertThat(c.effective?.id).isEqualTo("cuzk-p2003-2005")
        assertThat(c.fellBack).isFalse()
        assertThat(c.drawn?.id).isEqualTo("cuzk-p2003-2005-t2004")
        // Picking another period stores its newest year; picking the current one keeps the chosen year.
        c.onSelect(c.available.first { it.id == "cuzk-p2006-2008" })
        assertThat(h.prefs.historicEpoch).isEqualTo("cuzk-2008")
        controls(h, prague10).onSelect(controls(h, prague10).available.first { it.id == "cuzk-p2006-2008" })
        assertThat(h.prefs.historicEpoch).isEqualTo("cuzk-2008")
        // Zooming in shows that year.
        assertThat(controls(h, prague).effective?.id).isEqualTo("cuzk-2008")
    }

    @Test fun `a period stays listed while one of its years has data and leaves when all are empty`() {
        val h = Holder(MapLayerPrefs(historic = true, historicEpoch = "cuzk-2004"))
        val some = HistoricControls.of(h.prefs, prague10, h.update, {}, noData = setOf("cuzk-2003", "cuzk-2004"))
        assertThat(some.available.map { it.id }).contains("cuzk-p2003-2005")
        val none = HistoricControls.of(h.prefs, prague10, h.update, {}, noData = setOf("cuzk-2003", "cuzk-2004", "cuzk-2005"))
        assertThat(none.available.map { it.id }).doesNotContain("cuzk-p2003-2005")
        assertThat(none.fellBack).isTrue()
    }

    @Test fun `current roads stay on top by default and the switch is shared and persisted`() {
        val h = Holder()
        assertThat(controls(h, prague).roadsOnTop).isTrue()
        controls(h, prague).onRoadsOnTop(false)
        assertThat(controls(h, prague).roadsOnTop).isFalse()
        assertThat(h.prefs.historicRoads).isFalse()
    }

    @Test fun `opacity commits through the prefs and is applied live meanwhile`() {
        val h = Holder()
        var live = -1f
        val c = HistoricControls.of(h.prefs, prague, h.update, { live = it })
        c.onOpacityLive(0.5f)
        assertThat(live).isEqualTo(0.5f)
        c.onOpacityCommit(0.4f)
        assertThat(h.prefs.historicOpacity).isEqualTo(0.4f)
    }

    @Test fun `the layer choices survive the prefs round trip`() {
        val chosen = MapLayerPrefs(historic = true, historicEpoch = "cuzk-1999", historicOpacity = 0.5f, historicRoads = false)
        assertThat(UiPrefs().withMapLayerPrefs(chosen).mapLayerPrefs()).isEqualTo(chosen)
        assertThat(UiPrefs().mapLayerPrefs().historic).isFalse()
        assertThat(UiPrefs().mapLayerPrefs().historicRoads).isTrue()
    }

    @Test fun `the layer choices survive a new store on the same file`() = runTest {
        val ds = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "ui.preferences_pb") }
        UiPrefsStore(ds).update { it.withMapLayerPrefs(it.mapLayerPrefs().copy(historic = true, historicEpoch = "cuzk-2015", historicOpacity = 0.3f)) }
        val p = UiPrefsStore(ds).prefs.first().mapLayerPrefs()
        assertThat(p.historic).isTrue()
        assertThat(p.historicEpoch).isEqualTo("cuzk-2015")
        assertThat(p.historicOpacity).isEqualTo(0.3f)
        assertThat(HistoricImagery.byId(p.historicEpoch)).isNotNull()
    }
}
