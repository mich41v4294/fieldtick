package app.fieldtick.geosearch

import app.fieldtick.model.coverage.GeoPoint

enum class LocalKind { FIND, SESSION, AREA, WAYPOINT, MEMBER, COMMUNITY }

/** Something of the user's own that can be searched (the app builds these from its state). [extraText]: note, label id, layer name. */
data class LocalItem(
    val kind: LocalKind,
    /** Opaque id the app resolves on tap. */
    val id: String,
    val title: String,
    val subtitle: String = "",
    val extraText: List<String> = emptyList(),
    val lat: Double,
    val lon: Double,
)

enum class ResultSection { COORDINATES, LOCAL, PLACES, ONLINE }

enum class ResultKind { COORDINATES, FIND, SESSION, AREA, WAYPOINT, MEMBER, COMMUNITY, CITY, TOWN, VILLAGE, MOUNTAIN, MINE, PLACE }

data class SearchResult(
    val section: ResultSection,
    val kind: ResultKind,
    /** Stable list key; for local results "kind:id". */
    val key: String,
    val title: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double,
    /** Metres from the reference point (me / map centre), when known. */
    val distanceM: Double?,
    /** [LocalItem.id] for local results. */
    val ref: String? = null,
    /** Offline places: the nearest larger settlement ("Ostrov"), so several places of one name can be told apart; null when unknown. */
    val near: String? = null,
)

object SearchRanking {
    private const val NEARBY_M = 150_000.0

    fun local(items: List<LocalItem>, query: String, near: GeoPoint?, limit: Int = 8): List<SearchResult> {
        val q = Fold.fold(query)
        if (q.length < 2) return emptyList()
        val tokens = q.split(' ').filter { it.isNotEmpty() }
        val qNoDash = q.replace("-", "")
        val scored = items.mapNotNull { it to (score(it, q, qNoDash, tokens) ?: return@mapNotNull null) }
        return scored.map { (item, s) ->
            Triple(item, s, near?.let { GeoDistance.metres(it.lat, it.lon, item.lat, item.lon) })
        }.sortedWith(compareByDescending<Triple<LocalItem, Int, Double?>> { it.second }.thenBy { it.third ?: Double.MAX_VALUE })
            .take(limit)
            .map { (i, _, d) ->
                SearchResult(ResultSection.LOCAL, i.kind.toResult(), "${i.kind}:${i.id}", i.title, i.subtitle, i.lat, i.lon, d, i.id)
            }
    }

    private fun score(i: LocalItem, q: String, qNoDash: String, tokens: List<String>): Int? {
        val title = Fold.fold(i.title)
        val others = i.extraText.map { Fold.fold(it) }
        return when {
            title == q -> 100
            title.startsWith(q) -> 80
            title.split(' ').any { it.startsWith(q) } -> 60
            others.any { it == q || it.replace("-", "") == qNoDash } -> 90
            tokens.all { t -> title.contains(t) || others.any { it.contains(t) } } -> if (title.contains(q)) 40 else 20
            else -> null
        }
    }

    private fun LocalKind.toResult() = when (this) {
        LocalKind.FIND -> ResultKind.FIND
        LocalKind.SESSION -> ResultKind.SESSION
        LocalKind.AREA -> ResultKind.AREA
        LocalKind.WAYPOINT -> ResultKind.WAYPOINT
        LocalKind.MEMBER -> ResultKind.MEMBER
        LocalKind.COMMUNITY -> ResultKind.COMMUNITY
    }

    private fun PlaceKind.toResult() = when (this) {
        PlaceKind.CITY -> ResultKind.CITY
        PlaceKind.TOWN -> ResultKind.TOWN
        PlaceKind.VILLAGE -> ResultKind.VILLAGE
        PlaceKind.MOUNTAIN -> ResultKind.MOUNTAIN
        PlaceKind.MINE -> ResultKind.MINE
        PlaceKind.OTHER -> ResultKind.PLACE
    }

    /** Same name, kind and country within this distance are one place listed twice (GeoNames has such duplicates). */
    private const val DUPLICATE_M = 2_000.0

    /**
     * Offline places: exact name, then primary-name prefix matches, nearby before far, bigger first. Entries that are the
     * same place listed twice (same folded name, kind and country, within [DUPLICATE_M]) collapse into the one closest to
     * [near] (the bigger one without a reference). With a [gazetteer] each result also names the nearest larger
     * settlement ([SearchResult.near]), which tells apart the many villages of one name.
     */
    fun places(matches: List<GazetteerMatch>, near: GeoPoint?, limit: Int = 10, gazetteer: Gazetteer? = null): List<SearchResult> {
        data class S(val m: GazetteerMatch, val d: Double?)
        val scored = matches.map { S(it, near?.let { n -> GeoDistance.metres(n.lat, n.lon, it.place.lat, it.place.lon) }) }
        val kept = ArrayList<S>()
        for (s in scored) {
            val p = s.m.place
            val i = kept.indexOfFirst { k ->
                val q = k.m.place
                q.kind == p.kind && q.country == p.country && Fold.fold(q.name) == Fold.fold(p.name) && GeoDistance.metres(q.lat, q.lon, p.lat, p.lon) < DUPLICATE_M
            }
            if (i < 0) { kept += s; continue }
            val k = kept[i]
            val better = if (s.d != null && k.d != null) s.d < k.d else s.m.place.population > k.m.place.population
            if (better) kept[i] = S(s.m.copy(primary = s.m.primary || k.m.primary, exact = s.m.exact || k.m.exact), s.d)
        }
        val top = kept
            .sortedWith(
                compareByDescending<S> { it.m.exact }
                    // exact: a big city under an exonym first; otherwise places near me before far ones
                    .thenByDescending { if (it.m.exact) it.m.place.population >= 100_000 else (it.d ?: Double.MAX_VALUE) <= NEARBY_M }
                    .thenByDescending { it.m.primary }
                    .thenByDescending { (it.d ?: Double.MAX_VALUE) <= NEARBY_M }
                    .thenByDescending { it.m.place.population }
                    .thenBy { it.d ?: Double.MAX_VALUE },
            )
            .take(limit)
        val nearest = gazetteer?.nearestLarger(top.map { it.m.place }) ?: List(top.size) { null }
        return top.mapIndexed { i, (m, d) ->
            val p = m.place
            SearchResult(ResultSection.PLACES, p.kind.toResult(), "gz:${p.name}:${p.lat}:${p.lon}", p.name, p.country, p.lat, p.lon, d, near = nearest[i]?.name)
        }
    }

    /** Online hits not already shown by the offline list (same folded name within 5 km). */
    fun online(places: List<OnlinePlace>, offline: List<SearchResult>, near: GeoPoint?): List<SearchResult> =
        places.filterNot { o ->
            offline.any { g -> Fold.fold(g.title) == Fold.fold(o.name) && GeoDistance.metres(g.lat, g.lon, o.lat, o.lon) < 5_000 }
        }.map { o ->
            SearchResult(
                ResultSection.ONLINE, o.kind.let { it.toResult() }, "on:${o.source}:${o.name}:${o.lat}:${o.lon}", o.name, o.subtitle, o.lat, o.lon,
                near?.let { GeoDistance.metres(it.lat, it.lon, o.lat, o.lon) },
            )
        }

    fun coordinates(point: GeoPoint, near: GeoPoint?): SearchResult =
        SearchResult(ResultSection.COORDINATES, ResultKind.COORDINATES, "coord", "%.5f, %.5f".format(java.util.Locale.ROOT, point.lat, point.lon), "", point.lat, point.lon, near?.let { GeoDistance.metres(it.lat, it.lon, point.lat, point.lon) })

    /** Everything in display order: coordinates, my data, offline places, online places. */
    fun merge(coordinate: SearchResult?, local: List<SearchResult>, places: List<SearchResult>, online: List<SearchResult>): List<SearchResult> =
        listOfNotNull(coordinate) + local + places + online
}
