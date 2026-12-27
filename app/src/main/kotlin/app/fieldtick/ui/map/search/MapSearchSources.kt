package app.fieldtick.ui.map.search

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.fieldtick.community.CommunityGraph
import app.fieldtick.geosearch.Fold
import app.fieldtick.geosearch.OnlineSearch
import java.util.Locale
import app.fieldtick.geosearch.Gazetteer
import app.fieldtick.geosearch.LocalItem
import app.fieldtick.geosearch.LocalKind
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.IndexedCustomLayer
import app.fieldtick.model.CustomMapLayer
import app.fieldtick.qr.LabelId
import app.fieldtick.data.db.FindWithRock
import app.fieldtick.ui.map.AreaRow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.FileNotFoundException

/** Builds the searchable local items from what the Map tab already holds (nothing is copied to disk). */
internal object MapSearchSources {
    private const val MAX_WAYPOINTS = 20_000

    fun finds(rows: List<FindWithRock>): List<LocalItem> = rows.mapNotNull { r ->
        val f = r.find
        val lat = f.lat ?: return@mapNotNull null
        val lon = f.lon ?: return@mapNotNull null
        val label = LabelId.fromUuid(f.uuid)
        LocalItem(
            LocalKind.FIND, f.id.toString(),
            title = f.name.ifBlank { f.note.ifBlank { "#${f.id}" } },
            subtitle = label,
            extraText = listOf(label, f.note).filter { it.isNotBlank() },
            lat = lat, lon = lon,
        )
    }

    fun waypoints(layers: List<CustomMapLayer>): List<LocalItem> {
        val out = ArrayList<LocalItem>()
        for (layer in layers) for ((i, w) in layer.waypoints.withIndex()) {
            if (w.name.isBlank() || out.size >= MAX_WAYPOINTS) continue
            out += LocalItem(LocalKind.WAYPOINT, "${layer.sourceId}:$i", w.name, layer.name, listOf(w.comment, w.description).filter { it.isNotBlank() }, w.lat, w.lon)
        }
        return out
    }

    internal fun areas(rows: List<AreaRow>): List<LocalItem> = rows.mapNotNull { a ->
        // The point only ranks the result by distance; picking it fits the map to the area's bounds (see MapRoute).
        val c = a.bounds?.center ?: return@mapNotNull null
        LocalItem(LocalKind.AREA, a.id.toString(), a.name, a.sourceLabel, emptyList(), c.lat, c.lon)
    }

    fun members(group: GroupMapState): List<LocalItem> = group.members.filter { group.shows(it) }.map {
        LocalItem(LocalKind.MEMBER, it.id, it.name, "", emptyList(), it.lat, it.lon)
    }

    /** Names of the big imported layers live in their on-disk index; scanned off the main thread, stopping at [limit] hits. */
    suspend fun indexed(layers: List<IndexedCustomLayer>, query: String, limit: Int = 6): List<LocalItem> {
        val q = Fold.fold(query)
        if (q.length < 2) return emptyList()
        val out = ArrayList<LocalItem>()
        for (layer in layers) {
            val n = layer.index.pointCount
            var i = 0
            while (i < n && out.size < limit) {
                if (i and 0x3FF == 0) currentCoroutineContext().ensureActive()
                val l = layer.index.label(i)
                if (l != null && l.name.isNotBlank() && Fold.fold(l.name).contains(q)) {
                    out += LocalItem(LocalKind.WAYPOINT, "${layer.id}#$i", l.name, layer.name, emptyList(), l.lat, l.lon)
                }
                i++
            }
        }
        return out
    }

    @Volatile private var gazetteer: Gazetteer? = null
    @Volatile private var online: OnlineSearch? = null

    /** The bundled GeoNames gazetteer, read once per process; an app built without the asset still searches everything else. */
    fun gazetteer(context: Context): Gazetteer = gazetteer ?: synchronized(this) {
        gazetteer ?: try {
            context.applicationContext.assets.open("gazetteer/places.ftgz").use { Gazetteer.open(it) }
        } catch (_: FileNotFoundException) {
            Gazetteer.EMPTY
        } catch (_: IllegalArgumentException) {
            Gazetteer.EMPTY
        }.also { gazetteer = it }
    }

    /** One online searcher per process, so the result cache and Nominatim's 1 request/second gap survive closing the search. */
    fun online(context: Context): OnlineSearch = online ?: synchronized(this) {
        online ?: OnlineSearch.create(CommunityGraph.userAgent(context.applicationContext), Locale.getDefault().language).also { online = it }
    }

    fun isOnline(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

/** Last searches, kept on the device only (never sent anywhere). */
internal class RecentSearches(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("map_search", Context.MODE_PRIVATE)

    fun load(): List<String> = prefs.getString("recent", "")!!.split('\n').filter { it.isNotBlank() }

    fun add(query: String): List<String> {
        val q = query.trim()
        if (q.length < 2) return load()
        val next = (listOf(q) + load().filterNot { Fold.fold(it) == Fold.fold(q) }).take(8)
        prefs.edit().putString("recent", next.joinToString("\n")).apply()
        return next
    }

    fun clear() { prefs.edit().remove("recent").apply() }
}
