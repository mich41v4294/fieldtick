package app.fieldtick.map

import app.fieldtick.geo.WebMercator
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HistoricPeriodsTest {
    private val pragueTile = Triple(9, 276, 173)
    private fun year(y: Int) = HistoricImagery.byId("cuzk-$y")!!
    private fun period(from: Int) = HistoricPeriods.ALL.first { it.from == from }

    @Test fun `the archive years are grouped into the ten periods`() {
        assertThat(HistoricPeriods.ALL.map { "${it.from}-${it.to}" }).containsExactly(
            "1998-2002", "2003-2005", "2006-2008", "2009-2011", "2012-2013", "2014-2015", "2016-2017", "2018-2019", "2020-2021", "2022-2023",
        ).inOrder()
        assertThat(HistoricPeriods.ALL.sumOf { it.years.size }).isEqualTo(26)
        assertThat(HistoricPeriods.ALL.map { it.grey }.count { it }).isEqualTo(1)
    }

    @Test fun `the years of every period together cover Czechia from west to east`() {
        for (p in HistoricPeriods.ALL) {
            var lon = 12.2
            while (lon <= 18.8) {
                val point = GeoBounds(49.8, lon, 49.9, lon)
                assertThat(p.years.any { it.covers(point) }).isTrue()
                lon += 0.1
            }
        }
    }

    @Test fun `periods show below zoom 11 point 5 with the tolerance and years from there`() {
        assertThat(HistoricPeriods.showsPeriods(11.4)).isTrue()
        assertThat(HistoricPeriods.showsPeriods(11.5)).isFalse()
        assertThat(HistoricPeriods.showsPeriods(14.0)).isFalse()
        assertThat(HistoricPeriods.showsPeriods(null)).isFalse()
    }

    @Test fun `collapse replaces the archive years by one entry per period and keeps the others`() {
        val all = HistoricImagery.EPOCHS
        val entries = HistoricPeriods.collapse(all)
        assertThat(entries.count { HistoricPeriods.isPeriod(it) }).isEqualTo(10)
        assertThat(entries.map { it.id }).contains("cuzk-current")
        assertThat(entries.map { it.id }).contains("cenia-ortofotomapa-historicka")
        assertThat(entries.none { it.id.matches(Regex("cuzk-\\d{4}")) }).isTrue()
        val first = entries.first { HistoricPeriods.isPeriod(it) }
        assertThat(first.id).isEqualTo("cuzk-p1998-2002")
        assertThat(first.yearLabel).isEqualTo("1998\u20132002")
        assertThat(entries.map { it.year }).isInOrder()
    }

    @Test fun `a period entry is selected for a chosen year inside it and picking stores the chosen year or the newest`() {
        val entries = HistoricPeriods.collapse(listOf(year(2003), year(2004), year(2005), year(2006)))
        val p = entries.first { it.id == "cuzk-p2003-2005" }
        assertThat(HistoricPeriods.effective(entries, "cuzk-2004")).isEqualTo(p)
        assertThat(HistoricPeriods.holds(p, "cuzk-2004")).isTrue()
        assertThat(HistoricPeriods.holds(p, "cuzk-2006")).isFalse()
        assertThat(HistoricPeriods.storedId(p, "cuzk-2004")).isEqualTo("cuzk-2004")
        assertThat(HistoricPeriods.storedId(p, "cuzk-2006")).isEqualTo("cuzk-2005")
        assertThat(HistoricPeriods.storedId(entries.first { it.id == "cuzk-p2006-2008" }, "cuzk-2004")).isEqualTo("cuzk-2008")
        // An individual entry stores its own id.
        assertThat(HistoricPeriods.storedId(HistoricImagery.byId("cuzk-current")!!, "cuzk-2004")).isEqualTo("cuzk-current")
    }

    @Test fun `a chosen year whose period is not listed falls to the nearest entry`() {
        val entries = HistoricPeriods.collapse(listOf(year(2003), year(2012)))
        assertThat(HistoricPeriods.effective(entries, "cuzk-2007")!!.id).isEqualTo("cuzk-p2003-2005")
    }

    @Test fun `the chosen year is on top and the others follow by distance, the newer first on a tie`() {
        val drawn = HistoricPeriods.rendered(HistoricPeriods.entry(period(2003)), "cuzk-2004")
        assertThat(drawn.id).isEqualTo("cuzk-p2003-2005-t2004")
        assertThat((drawn.source as HistoricTileSource.WmsComposite).members.map { it.id }).containsExactly("cuzk-2004", "cuzk-2005", "cuzk-2003").inOrder()
        val newest = HistoricPeriods.rendered(HistoricPeriods.entry(period(2003)), "cuzk-2000")
        assertThat(newest.id).isEqualTo("cuzk-p2003-2005-t2005")
        assertThat((newest.source as HistoricTileSource.WmsComposite).members.map { it.id }).containsExactly("cuzk-2005", "cuzk-2004", "cuzk-2003").inOrder()
    }

    @Test fun `the colour composite is one GetMap with the top year as the last layer`() {
        val drawn = HistoricPeriods.rendered(HistoricPeriods.entry(period(2003)), "cuzk-2004")
        val url = drawn.source.tileUrl(9, 276, 173)
        assertThat(url).contains("LAYERS=2003,2005,2004&STYLES=raster,raster,raster")
        assertThat(url).contains("FORMAT=image/png&TRANSPARENT=TRUE")
    }

    @Test fun `a drawn period parses back from its tile path id only when it is a real one`() {
        assertThat(HistoricPeriods.renderedById("cuzk-p2003-2005-t2004")!!.id).isEqualTo("cuzk-p2003-2005-t2004")
        assertThat(HistoricPeriods.renderedById("cuzk-p2003-2005-t1999")).isNull()
        assertThat(HistoricPeriods.renderedById("cuzk-p2003-2006-t2004")).isNull()
        assertThat(HistoricPeriods.renderedById("cuzk-2004")).isNull()
        assertThat(HistoricPeriods.renderedById(null)).isNull()
    }

    @Test fun `the proxy routes a colour period to the server composite and the grey one to the device`() {
        val (z, x, y) = pragueTile
        val colour = MapProxy.route("/historic/cuzk-p2003-2005-t2004/$z/$x/$y.png")
        assertThat(colour).isInstanceOf(MapProxy.Route.CollarTile::class.java)
        assertThat((colour as MapProxy.Route.CollarTile).url).contains("LAYERS=2003,2005,2004")
        val grey = MapProxy.route("/historic/cuzk-p1998-2002-t2002/$z/$x/$y.png") as MapProxy.Route.CompositeTile
        // Every year that reaches the tile, the top year first; 2002 is a strip east of Prague and out of the tile.
        assertThat(grey.members.map { it.first }).containsExactly("cuzk-2001", "cuzk-2000", "cuzk-1999", "cuzk-1998").inOrder()
        assertThat(grey.members.all { it.second.contains("TRANSPARENT=TRUE") }).isTrue()
        assertThat(grey.bounds).isEqualTo(WebMercator.tileBounds(z, x, y))
        assertThat(MapProxy.route("/historic/cuzk-p2003-2005-t2004/$z/$x/$y.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
        assertThat(MapProxy.route("/historic/cuzk-p2003-2005-t2004/3/4/2.png")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }
}
