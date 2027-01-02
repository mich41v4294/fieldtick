package app.fieldtick.ui.map

import app.fieldtick.community.data.CommunityLabel as ZhavaLabel
import app.fieldtick.community.data.CommunityPhoto as ZhavaPhoto
import app.fieldtick.community.data.CommunityPoint as ZhavaPoint
import app.fieldtick.community.data.CommunityPointDetail as ZhavaPointDetail
import app.fieldtick.community.data.CommunityRoute as ZhavaRouteSummary
import app.fieldtick.community.data.CommunityRouteDetail as ZhavaRouteDetail
import app.fieldtick.community.data.CommunitySearchHit as ZhavaSearchHit
import app.fieldtick.community.data.CommunitySpectrum as ZhavaSpectrum
import app.fieldtick.community.data.CommunityStation as ZhavaStation
import app.fieldtick.community.data.CommunityStationHistory as ZhavaStationHistory
import app.fieldtick.community.data.DoseUnits
import app.fieldtick.community.data.FilterCapabilities
import app.fieldtick.community.data.LoadError
import app.fieldtick.community.data.Loaded
import app.fieldtick.community.data.NearMe
import app.fieldtick.community.data.NearbyCandidates
import app.fieldtick.community.data.OwnFind
import app.fieldtick.community.data.RecordKind as ZhavaKind
import app.fieldtick.community.data.RouteSample
import app.fieldtick.community.data.StationSample
import app.fieldtick.community.ui.CommunityUiState
import app.fieldtick.community.ui.DataStatus
import app.fieldtick.community.ui.LayerState
import app.fieldtick.community.ui.NearMeState
import app.fieldtick.community.ui.Panel
import app.fieldtick.community.ui.Remote
import app.fieldtick.community.ui.RoutesInView
import app.fieldtick.community.ui.SearchRow
import app.fieldtick.community.ui.SearchState
import app.fieldtick.community.ui.Selection
import app.fieldtick.map.LatLon
import app.fieldtick.map.MapPosition
import app.fieldtick.bfs.BfsSourceInfo
import app.fieldtick.bfs.data.BfsJson
import app.fieldtick.safecast.SafecastSourceInfo
import app.fieldtick.zhava.ZhavaSourceInfo
import app.fieldtick.safecast.data.SafecastJson
import app.fieldtick.safecast.data.SafecastUnits
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Invented sample data around a fictional mine dump (no real places, people or values). */
object ZhavaSamples {
    /** Everything off (the Map tab without community layers). */
    fun off() = CommunityUiState(layers = listOf(safecastOff(), LayerState(info = ZhavaSourceInfo.INFO, enabled = false)))

    const val NOW = 1_797_000_000_000L // 2026-12-10
    private const val H = 3_600_000L

    private val values = listOf(0.11, 0.14, 0.18, 0.22, 0.35, 0.48, 0.62, 0.9, 1.4, 2.6, 4.1, 7.5, 0.16, 0.13, 0.25, 0.31, 12.0, 0.09, 0.2, 0.55)

    val points: List<ZhavaPoint> = values.mapIndexed { i, v ->
        val a = i * 0.9
        val r = 0.004 + (i % 5) * 0.0035
        ZhavaPoint(
            id = 1000L + i,
            lat = 49.70 + r * sin(a),
            lon = 13.95 + r * 1.5 * cos(a),
            reading = DoseUnits.reading(v, "µSv/h"),
            title = listOf("Halda pod lesem", "Odval u potoka", "Štola Jan – vchod", "Kámen s uraninitem", "Cesta k haldě")[i % 5] + " ${i + 1}",
            imageUrl = if (i % 3 == 0) "https://www.zhavamista.cz/data/documents/1/2/$i.jpg" else null,
            thumbUrl = if (i % 3 == 0) "https://www.zhavamista.cz/data/cache/r/w320-h180/1/2/$i.jpg" else null,
            createdMs = null,
            device = null,
            temporary = false,
            obsolete = false,
        )
    } + DoseUnits.reading(48.0, "cps").let { r ->
        listOf(ZhavaPoint(1100, 49.703, 13.962, r, "Měření v impulzech", null, null, null, null, false, false))
    }

    val stations = listOf(
        ZhavaStation(7, "ST-07", "Stanice Pod Kopcem", 49.712, 13.935, "gamma", "GM tube", 520.0, "station_op", DoseUnits.reading(0.12, "µSv/h"), NOW - 20 * 60_000),
    )

    val position = MapPosition(49.699, 13.951, 6f, 30f)

    val ownFinds = listOf(
        OwnFind("41", 49.7008, 13.9528, "Můj vzorek – smolinec?", 3.1),
        OwnFind("42", 49.6975, 13.9490, "Halda B, horní část", 0.8),
    )

    val pointDetail = ZhavaPointDetail(
        id = 1009, title = "Odval u potoka 10", reading = DoseUnits.reading(2.6, "µSv/h"),
        createdMs = NOW - 40 * 24 * H, comment = "Zvýšené hodnoty na kamenech v levé části odvalu. Kontaktně až 4 µSv/h, ve výšce 1 m kolem 0,4.",
        lat = points[9].lat, lon = points[9].lon, elevationM = 512.0, device = "RadiaCode-110", radiation = "γ", measureLength = "60 s",
        locationName = "Okolí obce (fiktivní)", authorNick = "geiger_fan",
        labels = listOf(ZhavaLabel("uran", 0xFFEF4444.toInt()), ZhavaLabel("odval", null)),
        photos = listOf(
            ZhavaPhoto("https://www.zhavamista.cz/data/cache/r/w320-h180/a.jpg", "https://www.zhavamista.cz/data/cache/r/w600-h400/a.jpg"),
            ZhavaPhoto("https://www.zhavamista.cz/data/cache/r/w320-h180/b.jpg", "https://www.zhavamista.cz/data/cache/r/w600-h400/b.jpg"),
            ZhavaPhoto("https://www.zhavamista.cz/data/cache/r/w320-h180/c.jpg", "https://www.zhavamista.cz/data/cache/r/w600-h400/c.jpg"),
        ),
        temporary = false, obsolete = false,
    )

    val routes = listOf(
        ZhavaRouteSummary(501, "Okruh kolem hald", 0.09, 3.8, 5400, "RadiaCode-103", NOW - 12 * 24 * H, "geiger_fan"),
        ZhavaRouteSummary(502, "Údolím k štole", 0.1, 1.2, 2100, "Raysid", NOW - 200 * 24 * H, "uran_hunter"),
        ZhavaRouteSummary(503, "Večerní procházka", 0.08, 0.3, 800, "RadiaCode-110", NOW - 3 * 24 * H, "mapper"),
    )

    val routeSamples: List<RouteSample> = (0 until 240).map { i ->
        val t = i / 239.0
        val bump = 3.5 * exp(-((t - 0.62) * 14).let { it * it })
        RouteSample(49.694 + t * 0.012, 13.938 + sin(t * 6) * 0.006 + t * 0.02, 0.11 + bump + (i % 7) * 0.01, NOW - (240 - i) * 5_000L)
    }

    val routeDetail = ZhavaRouteDetail(
        id = 501, name = "Okruh kolem hald", description = "Pomalá chůze, detektor 10 cm nad zemí.", createdMs = NOW - 12 * 24 * H,
        authorNick = "geiger_fan", device = "RadiaCode-103", locationName = "Fiktivní revír", minMicroSvH = 0.09, maxMicroSvH = 3.8,
        avgMicroSvH = 0.34, durationS = 4_200.0, pointsCount = 5400, samples = routeSamples,
    )

    val stationHistory = ZhavaStationHistory(7, (0 until 72).map { i -> StationSample(NOW - (72 - i) * H, 0.115 + 0.01 * sin(i / 5.0) + if (i in 40..44) 0.03 else 0.0) })

    val spectrum = ZhavaSpectrum(
        id = 90, name = "Smolinec z haldy", description = "Vzorek 2 cm, 30 min.", device = "RadiaCode-110", createdMs = NOW - 5 * 24 * H,
        measurementTimeS = 1800.0, lat = 49.701, lon = 13.953, laboratory = null,
        energiesKeV = DoubleArray(1024) { it * 3.0 },
        counts = DoubleArray(1024) { i ->
            val e = i * 3.0
            fun peak(c: Double, a: Double, w: Double) = a * exp(-((e - c) / w).let { it * it })
            4000 * exp(-e / 260) + 30 + peak(186.0, 900.0, 9.0) + peak(352.0, 1500.0, 12.0) + peak(609.3, 2300.0, 16.0) + peak(1120.3, 500.0, 22.0) + peak(1764.5, 300.0, 28.0)
        },
    )

    private fun loaded(fetchedAgoMs: Long = 3 * H, error: LoadError? = null) = Loaded(points, NOW - fetchedAgoMs, fromCache = true, stale = false, error = error)

    private const val ZM = ZhavaSourceInfo.ID

    /** The Žhavá místa layer, switched on, with everything loaded. */
    fun zhavaLayer() = LayerState(
        info = ZhavaSourceInfo.INFO, enabled = true,
        status = DataStatus(fetchedAtMs = NOW - 3 * H, fromCache = true),
        allPoints = points, points = points, stations = stations, capabilities = FilterCapabilities.of(points),
        routes = RoutesInView(items = routes, needZoom = false),
    )

    /** The Safecast layer, off (the Žhavá-only screenshots must look as before the refactor). */
    fun safecastOff() = LayerState(info = SafecastSourceInfo.INFO, enabled = false, status = DataStatus())

    /** Registration order as in the app: Safecast first (below), Žhavá místa last (on top). */
    private fun state(zm: LayerState, sc: LayerState = safecastOff()) = CommunityUiState(layers = listOf(sc, zm), position = position, ownFinds = ownFinds)

    /** Copy with the Žhavá layer changed. */
    private fun CommunityUiState.zm(f: (LayerState) -> LayerState) = copy(layers = layers.map { if (it.id == ZM) f(it) else it })

    fun overview() = state(zhavaLayer())

    fun pointSelected() = overview().copy(selection = Selection.Point(ZM, points[9], 1009, Remote.Ready(Loaded(pointDetail, NOW - H, true, false))))

    fun pointLoading() = overview().copy(selection = Selection.Point(ZM, points[9], 1009, Remote.Loading))

    fun routeSelected() = overview().copy(selection = Selection.Route(ZM, routes[0], 501, Remote.Ready(Loaded(routeDetail, NOW, false, false))))

    fun stationSelected() = overview().copy(selection = Selection.Station(ZM, stations[0], 7, Remote.Ready(Loaded(stationHistory, NOW, false, false))))

    fun spectrumSelected() = overview().copy(
        selection = Selection.Spectrum(ZM, ZhavaSearchHit(ZhavaKind.SPECTRUM, 90, "Smolinec z haldy", 49.701, 13.953), 90, Remote.Ready(Loaded(spectrum, NOW, false, false))),
    )

    fun nearMe() = overview().copy(
        panel = Panel.NEAR_ME,
        nearMe = NearMeState.Ready(LatLon(position.lat, position.lon), true, NearMe.nearest(LatLon(position.lat, position.lon), points, stations, limit = 8, sourceId = ZM)),
    )

    fun filters() = overview().copy(panel = Panel.FILTERS, filtersFor = ZM).zm { it.copy(filter = it.filter.copy(minMicroSvH = 0.3, onlyPhotos = true)) }

    fun legend() = overview().copy(panel = Panel.LEGEND)

    fun routesPanel() = overview().copy(panel = Panel.ROUTES)

    fun search() = overview().copy(
        search = SearchState(
            query = "halda", active = true,
            local = points.filter { it.title!!.contains("Halda") }.take(4).map { SearchRow(ZhavaKind.POINT, it.id, it.title!!, it.lat, it.lon, it.reading.microSvH, ZM) },
            remote = Remote.Ready(
                Loaded(
                    listOf(
                        SearchRow(ZhavaKind.ROUTE, 501, "Okruh kolem hald", null, null, null, ZM),
                        SearchRow(ZhavaKind.SPECTRUM, 90, "Smolinec z haldy", 49.701, 13.953, null, ZM),
                    ),
                    NOW, false, false,
                ),
            ),
        ),
    )

    fun offlineCached() = overview().zm { it.copy(status = DataStatus(fetchedAtMs = NOW - 2 * 24 * H, fromCache = true, error = LoadError.OFFLINE)) }

    fun empty() = state(LayerState(info = ZhavaSourceInfo.INFO, enabled = true, status = DataStatus(error = LoadError.OFFLINE, empty = true))).copy(position = null, ownFinds = emptyList())

    fun heatmap() = overview().zm { it.copy(filter = it.filter.copy(heatmap = true)) }

    fun intro() = overview().zm { it.copy(showIntro = true) }

    // ---- Safecast (second source) ------------------------------------------------------------------

    private const val SC = SafecastSourceInfo.ID

    /** An invented bGeigie drive along a road through the area (cpm, converted with 334) + 3 raw readings. */
    val safecastPoints: List<ZhavaPoint> = (0 until 36).map { i ->
        val t = i / 35.0
        val cpm = 38.0 + 560.0 * exp(-((t - 0.55) * 7).let { it * it }) + (i % 4) * 3
        ZhavaPoint(
            id = 900_000L + i, lat = 49.6905 + t * 0.022, lon = 13.928 + t * 0.03 + sin(t * 7) * 0.0025,
            reading = SafecastUnits.reading(cpm, "cpm", null)!!, title = null, imageUrl = null, thumbUrl = null,
            createdMs = NOW - 400 * 24 * H + i * 5_000L, device = "bGeigie", temporary = false, obsolete = false,
            routeId = 51001, author = "#101",
        )
    } + listOf(
        ZhavaPoint(900_100, 49.7085, 13.9395, SafecastUnits.reading(64.0, "cpm", 999)!!, null, null, null, NOW - 900 * 24 * H, "Device #999", false, false, null, "#104"),
        ZhavaPoint(900_101, 49.7100, 13.9440, SafecastUnits.reading(0.13, "usv", null)!!, "Fictional meadow", null, null, NOW - 700 * 24 * H, null, false, false, null, "#102"),
    )

    fun safecastLayer() = LayerState(
        info = SafecastSourceInfo.INFO, enabled = true,
        status = DataStatus(fetchedAtMs = NOW - 20 * 60_000L, fromCache = false),
        allPoints = safecastPoints, points = safecastPoints, capabilities = FilterCapabilities.of(safecastPoints),
    )

    /** Invented BfS probes (made-up ids and values) around the fictional area; the third is not operating and unvalidated. */
    private val bfsStations = BfsJson.stations(
        """{"features":[
          {"geometry":{"type":"Point","coordinates":[13.93,49.72]},"properties":{"id":"DEZ9001","plz":"99001","name":"Testdorf","site_status":1,"height_above_sea":432,
            "start_measure":"2026-12-10T08:00:00Z","end_measure":"2026-12-10T09:00:00Z","value":0.111,"value_cosmic":0.044,"value_terrestrial":0.067,"unit":"µSv/h","validated":1,"duration":"1h"}},
          {"geometry":{"type":"Point","coordinates":[13.99,49.69]},"properties":{"id":"DEZ9002","plz":"99002","name":"Beispielstadt","site_status":1,"height_above_sea":310,
            "start_measure":"2026-12-10T08:00:00Z","end_measure":"2026-12-10T09:00:00Z","value":0.21,"value_cosmic":0.05,"value_terrestrial":0.16,"unit":"µSv/h","validated":1,"duration":"1h"}},
          {"geometry":{"type":"Point","coordinates":[13.96,49.74]},"properties":{"id":"DEZ9003","plz":"99003","name":"Musterberg","site_status":2,"height_above_sea":655,
            "start_measure":"2026-12-10T08:00:00Z","end_measure":"2026-12-10T09:00:00Z","value":0.34,"value_cosmic":0.06,"value_terrestrial":0.28,"unit":"µSv/h","validated":2,"duration":"1h"}}
        ]}""",
    )

    fun bfsLayer() = LayerState(
        info = BfsSourceInfo.INFO, enabled = true,
        status = DataStatus(fetchedAtMs = NOW - 20 * 60_000L, fromCache = false),
        allPoints = bfsStations.map { it.point }, points = bfsStations.map { it.point },
        capabilities = FilterCapabilities.of(bfsStations.map { it.point }),
    )

    /** A not operating, unvalidated probe open in the detail sheet. */
    fun bfsPointSelected(): CommunityUiState {
        val s = bfsStations.last()
        return state(bfsLayer()).copy(selection = Selection.Point(BfsSourceInfo.ID, s.point, s.point.id, Remote.Ready(Loaded(s.detail, NOW, true, false))))
    }

    /** Both sources on (Safecast below, Žhavá místa on top). */
    fun both() = state(zhavaLayer(), safecastLayer())

    fun bothLayersSheet() = both()

    fun safecastPointSelected(): CommunityUiState {
        val p = safecastPoints[19]
        return both().copy(selection = Selection.Point(SC, p, p.id, Remote.Ready(Loaded(SafecastJson.pointDetail(p), NOW, true, false))))
    }

    private fun safecastDriveSummary() = ZhavaRouteSummary(51001, "#51001", null, null, null, "bGeigie", null, null)

    private fun safecastDriveDetail(): ZhavaRouteDetail {
        val samples = safecastPoints.filter { it.routeId == 51001L }.map { RouteSample(it.lat, it.lon, it.reading.microSvH!!, it.createdMs) }
        val vals = samples.map { it.microSvH }
        return ZhavaRouteDetail(
            id = 51001, name = "Fictional valley drive", description = "Bike, sensor on the handlebar", createdMs = samples.first().timeMs,
            authorNick = "Test Rider", device = "bGeigie", locationName = "Fictional Town", minMicroSvH = vals.min(), maxMicroSvH = vals.max(),
            avgMicroSvH = vals.average(), durationS = 175.0, pointsCount = samples.size, samples = samples, truncatedFrom = 5400,
        )
    }

    fun safecastDriveSelected(): CommunityUiState {
        val d = safecastDriveDetail()
        return both().copy(selection = Selection.Route(SC, safecastDriveSummary(), 51001, Remote.Ready(Loaded(d, NOW, false, false))))
    }

    /** Both sources with route geometry already loaded, as after a viewport refresh. */
    fun bothRoutes(): CommunityUiState {
        val zmDetail = routeDetail.copy(id = routes[0].id, name = routes[0].name)
        val scDetail = safecastDriveDetail()
        val zmRoutes = RoutesInView(
            items = routes,
            needZoom = false,
            routeDetails = mapOf(zmDetail.id to Remote.Ready(Loaded(zmDetail, NOW, true, false))),
        )
        val scRoutes = RoutesInView(
            items = listOf(safecastDriveSummary()),
            needZoom = false,
            routeDetails = mapOf(scDetail.id to Remote.Ready(Loaded(scDetail, NOW, true, false))),
        )
        return state(
            zhavaLayer().copy(routes = zmRoutes),
            safecastLayer().copy(routes = scRoutes),
        )
    }

    fun nearMeBoth(): CommunityUiState {
        val from = LatLon(position.lat, position.lon)
        val items = NearMe.nearestAcross(from, listOf(NearbyCandidates(SC, safecastPoints, emptyList()), NearbyCandidates(ZM, points, stations)), limit = 10)
        return both().copy(panel = Panel.NEAR_ME, nearMe = NearMeState.Ready(from, true, items))
    }

    fun legendBoth() = both().copy(panel = Panel.LEGEND)

    /** Safecast just switched on: its first-use sheet. */
    fun safecastIntro() = state(zhavaLayer(), safecastLayer().copy(showIntro = true))

    /** Safecast on but zoomed out: nothing asked yet. */
    fun safecastNeedZoom() = state(zhavaLayer(), LayerState(info = SafecastSourceInfo.INFO, enabled = true, status = DataStatus(), needZoom = true))

    @Suppress("unused")
    fun loadedForVm() = loaded()
}
