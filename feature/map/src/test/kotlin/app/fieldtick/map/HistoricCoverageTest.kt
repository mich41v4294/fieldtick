package app.fieldtick.map

import app.fieldtick.model.Clock
import com.google.common.truth.Truth.assertThat
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HistoricCoverageTest {
    private val now = longArrayOf(1_000_000L)
    private val clock = Clock { now[0] }
    private fun year(y: Int) = HistoricImagery.byId("cuzk-$y")!!

    private fun tile(opaque: Boolean, level: Int = 120) = DecodedTile(32, 32, IntArray(32 * 32) { if (opaque) (0xFF shl 24) or (level shl 16) or (level shl 8) or level else 0 })

    private val prague = GeoBounds(50.0, 14.3, 50.15, 14.6)
    private val cell = HistoricCoverage.cellOf(prague, 11.5)!!

    @Test fun `the grid is two zoom levels coarser than the view and never finer than 7`() {
        assertThat(HistoricCoverage.cellOf(prague, 11.5)!!.z).isEqualTo(9)
        assertThat(HistoricCoverage.cellOf(prague, 8.0)!!.z).isEqualTo(7)
        assertThat(HistoricCoverage.cellOf(GeoBounds(50.0, 14.3, 50.002, 14.302), 16.2)!!.z).isEqualTo(14)
    }

    @Test fun `panning inside a cell keeps the cell and far away changes it`() {
        val moved = GeoBounds(50.01, 14.31, 50.16, 14.61)
        assertThat(HistoricCoverage.cellOf(moved, 11.5)).isEqualTo(cell)
        assertThat(HistoricCoverage.cellOf(GeoBounds(49.0, 17.0, 49.15, 17.3), 11.5)).isNotEqualTo(cell)
        assertThat(cell.bounds.intersects(prague)).isTrue()
    }

    @Test fun `no view, an invalid view or a huge one is not probed`() {
        assertThat(HistoricCoverage.cellOf(null, 11.0)).isNull()
        assertThat(HistoricCoverage.cellOf(GeoBounds(10.0, 10.0, 5.0, 5.0), 11.0)).isNull()
        assertThat(HistoricCoverage.cellOf(prague, null)).isNull()
        assertThat(HistoricCoverage.cellOf(GeoBounds(48.0, 11.0, 51.0, 19.0), 9.0)).isNull()
    }

    @Test fun `the probe is a 32 px transparent GetMap of the cell of one archive year`() {
        val url = HistoricCoverage.probeUrl(year(2000), cell)!!
        assertThat(url).startsWith("https://geoportal.cuzk.gov.cz/geoserver/wms_ortofoto_archiv/wms?SERVICE=WMS")
        assertThat(url).contains("LAYERS=2000&STYLES=raster")
        assertThat(url).contains("WIDTH=32&HEIGHT=32&FORMAT=image/png&TRANSPARENT=TRUE")
        // Outside the static footprint nothing is asked, and other sources are not probed.
        assertThat(HistoricCoverage.probeUrl(year(2009), cell)).isNull()
        assertThat(HistoricCoverage.probeUrl(HistoricImagery.byId("cuzk-current")!!, cell)).isNull()
        assertThat(HistoricCoverage.isProbed(year(2000))).isTrue()
        assertThat(HistoricCoverage.isProbed(HistoricImagery.byId("cenia-ortofotomapa-historicka")!!)).isFalse()
    }

    @Test fun `archive tile urls ask for transparency and the route cleans the collars`() {
        val url = year(2000).source.tileUrl(10, 553, 347)
        assertThat(url).endsWith("&FORMAT=image/png&TRANSPARENT=TRUE")
        assertThat(MapProxy.route("/historic/cuzk-2000/10/553/347.png")).isInstanceOf(MapProxy.Route.CollarTile::class.java)
        assertThat(MapProxy.route("/historic/cuzk-2000/10/553/347.jpg")).isInstanceOf(MapProxy.Route.NotFound::class.java)
    }

    @Test fun `imagery means an opaque pixel that is not a collar`() {
        assertThat(HistoricCoverage.hasImagery(tile(true))).isTrue()
        assertThat(HistoricCoverage.hasImagery(tile(false))).isFalse()
        assertThat(HistoricCoverage.hasImagery(tile(true, level = 0))).isFalse()
        val edge = DecodedTile(32, 32, IntArray(1024) { i -> if (i % 32 < 16) 0 else 0xFF000000.toInt() })
        assertThat(HistoricCoverage.hasImagery(edge)).isFalse()
    }

    @Test fun `static footprints hide a year before any request`() {
        val available = HistoricImagery.availableFor(prague)
        assertThat(available.map { it.id }).doesNotContain("cuzk-2002")
        assertThat(available.map { it.id }).doesNotContain("cuzk-2009")
        assertThat(available.map { it.id }).contains("cuzk-2000")
    }

    @Test fun `years without data leave the list and the rest stay`() {
        val available = HistoricImagery.availableFor(prague)
        val shown = HistoricCoverage.withoutEmpty(available, setOf("cuzk-2000"))
        assertThat(shown.map { it.id }).doesNotContain("cuzk-2000")
        assertThat(shown).hasSize(available.size - 1)
        assertThat(HistoricCoverage.withoutEmpty(available, emptySet())).isSameInstanceAs(available)
    }

    @Test fun `results are cached per year and cell, a second probe asks nothing`() = runTest {
        val calls = AtomicInteger()
        val repo = HistoricCoverageRepository({ url -> calls.incrementAndGet(); tile(opaque = "LAYERS=2000&" !in url) }, clock)
        val epochs = listOf(year(2000), year(2004))
        assertThat(repo.lookup("cuzk-2000", cell)).isNull()
        assertThat(repo.probe(cell, epochs)).isTrue()
        assertThat(calls.get()).isEqualTo(2)
        assertThat(repo.lookup("cuzk-2000", cell)).isFalse()
        assertThat(repo.lookup("cuzk-2004", cell)).isTrue()
        assertThat(repo.noData(cell, epochs)).containsExactly("cuzk-2000")
        assertThat(repo.probe(cell, epochs)).isFalse()
        assertThat(calls.get()).isEqualTo(2)
    }

    @Test fun `a failed probe keeps the year listed, is not repeated at once and retried later`() = runTest {
        val calls = AtomicInteger()
        var fail = true
        val repo = HistoricCoverageRepository({ calls.incrementAndGet(); if (fail) null else tile(false) }, clock, retryAfterMs = 60_000)
        repo.probe(cell, listOf(year(2000)))
        assertThat(repo.lookup("cuzk-2000", cell)).isNull()
        assertThat(repo.noData(cell, listOf(year(2000)))).isEmpty()
        repo.probe(cell, listOf(year(2000)))
        assertThat(calls.get()).isEqualTo(1)
        now[0] += 61_000
        fail = false
        assertThat(repo.probe(cell, listOf(year(2000)))).isTrue()
        assertThat(repo.lookup("cuzk-2000", cell)).isFalse()
    }

    @Test fun `a thrown fetch is an unknown year, not a crash`() = runTest {
        val repo = HistoricCoverageRepository({ error("boom") }, clock)
        assertThat(repo.probe(cell, listOf(year(2000)))).isFalse()
        assertThat(repo.lookup("cuzk-2000", cell)).isNull()
    }

    @Test fun `answers expire`() = runTest {
        val repo = HistoricCoverageRepository({ tile(true) }, clock, ttlMs = 1000)
        repo.probe(cell, listOf(year(2000)))
        assertThat(repo.lookup("cuzk-2000", cell)).isTrue()
        now[0] += 1001
        assertThat(repo.lookup("cuzk-2000", cell)).isNull()
    }

    @Test fun `the cache is an LRU`() = runTest {
        val repo = HistoricCoverageRepository({ tile(true) }, clock, maxEntries = 2)
        repo.probe(cell, listOf(year(2000), year(2004), year(2006)))
        assertThat(listOf("cuzk-2000", "cuzk-2004", "cuzk-2006").count { repo.lookup(it, cell) != null }).isEqualTo(2)
    }

    @Test fun `at most the allowed number of probes are in flight`() = runTest {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val repo = HistoricCoverageRepository({
            peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            gate.await()
            running.decrementAndGet()
            tile(true)
        }, clock, maxInFlight = 2)
        val job = async { repo.probe(cell, listOf(year(2000), year(2004), year(2006), year(2013))) }
        advanceUntilIdle()
        assertThat(peak.get()).isEqualTo(2)
        gate.complete(Unit)
        assertThat(job.await()).isTrue()
        assertThat(peak.get()).isEqualTo(2)
        assertThat(repo.noData(cell, listOf(year(2000)))).isEmpty()
    }

    @Test fun `nothing is probed where the archive years cannot draw yet`() {
        assertThat(HistoricCoverage.cellOf(prague, 7.4)).isNull()
        assertThat(HistoricCoverage.cellOf(prague, 7.5)).isNotNull()
    }

    @Test fun `a probe cancelled while running or waiting releases its claims so the year is probed again`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        var block = true
        val repo = HistoricCoverageRepository({
            calls.incrementAndGet()
            if (block) gate.await()
            tile(true)
        }, clock, maxInFlight = 1)
        val epochs = listOf(year(2000), year(2004))
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { repo.probe(cell, epochs) }
        // One request runs, the other waits for the permit; both keys are claimed.
        job.cancelAndJoin()
        block = false
        assertThat(repo.probe(cell, epochs)).isTrue()
        assertThat(repo.lookup("cuzk-2000", cell)).isTrue()
        assertThat(repo.lookup("cuzk-2004", cell)).isTrue()
    }
}
