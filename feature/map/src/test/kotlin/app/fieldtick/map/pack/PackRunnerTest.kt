package app.fieldtick.map.pack

import app.fieldtick.map.BaseMap
import app.fieldtick.map.GeoBounds
import app.fieldtick.map.MapLayerSelection
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** The runner against a mock tile server: tiles are fetched over HTTP, the interruption happens mid-step. */
class PackRunnerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: MockWebServer
    private val hits = java.util.concurrent.ConcurrentHashMap<String, Int>()

    @Before fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits.merge(request.path!!, 1, Int::plus)
                return MockResponse().setBody("tile:" + request.path)
            }
        }
        server.start()
    }

    @After fun stop() { server.shutdown() }

    private val client = OkHttpClient()
    private val tileCount = 6

    /** Downloads [tileCount] tiles; the done-set plays the role of MapLibre's database (resumable by itself). */
    private inner class Ports(val interruptAfter: Int? = null, val demFails: Int = 0) : PackPorts {
        val done = linkedSetOf<Int>()
        var demCalls = 0
        var communityCalls = 0
        override suspend fun mapTiles(pack: OfflinePack, onRegion: (Long) -> Unit): StepResult {
            onRegion(77)
            var bytes = 0L
            for (i in 0 until tileCount) {
                if (i in done) continue
                if (interruptAfter != null && done.size >= interruptAfter) throw CancellationException("user paused")
                val body = client.newCall(Request.Builder().url(server.url("/t/$i")).build()).execute().use { it.body!!.string() }
                bytes += body.length
                done += i
            }
            return StepResult.Done(done.size * 10L)
        }

        override suspend fun dem(pack: OfflinePack): StepResult {
            demCalls++
            return if (demCalls <= demFails) StepResult.Failed("offline") else StepResult.Done(500)
        }

        override suspend fun community(pack: OfflinePack): StepResult { communityCalls++; return StepResult.Done(100) }
    }

    private fun newPack(store: PackStore): OfflinePack {
        val req = PackRequest("j", GeoBounds(50.35, 12.88, 50.395, 12.95), 9, 12, BaseMap.TOPO, MapLayerSelection())
        return OfflinePack.create("p1", req, PackPlanner.plan(req, listOf("x")), 0).also { store.upsert(it) }
    }

    private fun runner(store: PackStore, ports: PackPorts, t: Long = 5_000L, delays: MutableList<Long> = mutableListOf()) =
        PackRunner(store, ports, now = { t }, retry = RetryPolicy(3, 1_000, 8_000), pause = { delays += it })

    @Test
    fun `pacing stays on while another pack still downloads`() = runBlocking {
        // Two packs at once (a resumed one next to a new one): the first to finish must not switch host pacing off.
        val store = PackStore(tmp.root.resolve("packs.json"))
        newPack(store)
        val second = OfflinePack.create("p2", PackRequest("k", GeoBounds(50.35, 12.88, 50.395, 12.95), 9, 12, BaseMap.TOPO, MapLayerSelection()), PackPlanner.plan(PackRequest("k", GeoBounds(50.35, 12.88, 50.395, 12.95), 9, 12, BaseMap.TOPO, MapLayerSelection()), listOf("x")), 0)
        store.upsert(second)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : PackPorts by Ports() {
            override suspend fun mapTiles(pack: OfflinePack, onRegion: (Long) -> Unit): StepResult {
                entered.complete(Unit)
                gate.await()
                return StepResult.Done(10)
            }
        }
        val long = launch { runner(store, slow).run("p2") }
        entered.await()
        assertThat(PackActivity.active).isTrue()
        runner(store, Ports()).run("p1")
        assertThat(PackActivity.active).isTrue()
        gate.complete(Unit)
        long.join()
        assertThat(PackActivity.active).isFalse()
    }

    @Test
    fun `interrupted pack resumes with unfinished work only`() = runBlocking {
        val store = PackStore(tmp.root.resolve("packs.json"))
        newPack(store)
        val ports = Ports(interruptAfter = 3)
        try { runner(store, ports).run("p1"); error("expected interruption") } catch (_: CancellationException) {}
        var p = store.get("p1")!!
        assertThat(p.paused).isTrue()
        assertThat(p.regionId).isEqualTo(77)
        assertThat(p.step(PackItemKind.MAP_TILES)!!.state).isEqualTo(StepState.PENDING)
        assertThat(p.complete).isFalse()
        assertThat(hits.values.sum()).isEqualTo(3)
        assertThat(PackActivity.active).isFalse()

        val resumed = Ports().also { it.done += ports.done }
        p = runner(store, resumed).run("p1")!!
        assertThat(p.complete).isTrue()
        assertThat(p.paused).isFalse()
        assertThat(p.completedMs).isEqualTo(5_000L)
        // Every tile was requested exactly once over both runs.
        assertThat(hits.keys).hasSize(tileCount)
        assertThat(hits.values.all { it == 1 }).isTrue()
        assertThat(p.storedBytes).isEqualTo(tileCount * 10L + 500 + 100)
    }

    @Test
    fun `finished steps do not run again`() = runBlocking {
        val store = PackStore(tmp.root.resolve("packs.json"))
        newPack(store)
        val ports = Ports()
        runner(store, ports).run("p1")
        runner(store, ports).run("p1")
        assertThat(ports.demCalls).isEqualTo(1)
        assertThat(hits.values.sum()).isEqualTo(tileCount)
    }

    @Test
    fun `transient failure retries with growing pauses then succeeds`() = runBlocking {
        val store = PackStore(tmp.root.resolve("packs.json"))
        newPack(store)
        val delays = mutableListOf<Long>()
        val ports = Ports(demFails = 2)
        val p = runner(store, ports, delays = delays).run("p1")!!
        assertThat(delays).containsExactly(1_000L, 2_000L).inOrder()
        assertThat(p.step(PackItemKind.DEM)!!.state).isEqualTo(StepState.DONE)
        assertThat(ports.demCalls).isEqualTo(3)
    }

    @Test
    fun `step that keeps failing is left failed and the others still finish`() = runBlocking {
        val store = PackStore(tmp.root.resolve("packs.json"))
        newPack(store)
        val ports = Ports(demFails = 99)
        val p = runner(store, ports).run("p1")!!
        assertThat(p.step(PackItemKind.DEM)!!.state).isEqualTo(StepState.FAILED)
        assertThat(p.step(PackItemKind.DEM)!!.error).isEqualTo("offline")
        assertThat(p.step(PackItemKind.MAP_TILES)!!.state).isEqualTo(StepState.DONE)
        assertThat(p.complete).isFalse()
        assertThat(p.completedMs).isNull()
        // A later run retries only the failed step.
        val again = runner(store, Ports().also { it.done += ports.done }).run("p1")!!
        assertThat(again.step(PackItemKind.DEM)!!.state).isEqualTo(StepState.DONE)
        assertThat(again.complete).isTrue()
    }

    @Test
    fun `unexpected exception is a failure, not a crash`() = runBlocking {
        val store = PackStore(tmp.root.resolve("packs.json"))
        newPack(store)
        val bad = object : PackPorts {
            override suspend fun mapTiles(pack: OfflinePack, onRegion: (Long) -> Unit): StepResult = throw IOException("boom")
            override suspend fun dem(pack: OfflinePack) = StepResult.Done(1)
            override suspend fun community(pack: OfflinePack) = StepResult.Done(1)
        }
        val p = runner(store, bad).run("p1")!!
        assertThat(p.step(PackItemKind.MAP_TILES)!!.error).isEqualTo("boom")
    }
}
