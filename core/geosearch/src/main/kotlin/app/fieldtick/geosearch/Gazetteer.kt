package app.fieldtick.geosearch

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class PlaceKind { CITY, TOWN, VILLAGE, MOUNTAIN, MINE, OTHER }

/** One gazetteer entry as stored. */
data class GazetteerPlace(
    val name: String,
    val lat: Double,
    val lon: Double,
    val kind: PlaceKind,
    val country: String,
    val population: Int,
)

/** A prefix match: the place, and whether the typed text matched its primary name (not just an alternate / later word). */
data class GazetteerMatch(val place: GazetteerPlace, val primary: Boolean, val exact: Boolean)

/**
 * Compact offline gazetteer: one binary file, places sorted by nothing in particular plus a sorted index of folded
 * name keys (the name and every alternate, plus the suffix starting at each later word) so "jachymov" and "st joa" find
 * "Jáchymov" and "Sankt Joachimsthal" by binary search. Layout (big endian):
 *
 *     "FTGZ" version:u8 placeCount:i32 keyCount:i32 stringsLen:i32
 *     places: nameOff:i32 latE5:i32 lonE5:i32 population:i32 kind:u8 cc:2 bytes      (19 bytes each)
 *     keys:   keyOff:i32 placeIdx:i32 flags:u8 (1 = key is the primary name)           (9 bytes each), sorted by key bytes
 *     strings: u16 length + UTF-8, addressed by offset
 */
class Gazetteer private constructor(private val buf: ByteBuffer) {
    private val placeCount: Int
    private val keyCount: Int
    private val placesOff: Int
    private val keysOff: Int
    private val stringsOff: Int

    init {
        buf.order(ByteOrder.BIG_ENDIAN)
        require(buf.limit() >= HEADER && buf.getInt(0) == MAGIC && buf.get(4).toInt() == VERSION) { "Not a gazetteer file" }
        placeCount = buf.getInt(5)
        keyCount = buf.getInt(9)
        val stringsLen = buf.getInt(13)
        // The counts come from the file: check them in Long arithmetic (an Int product wraps and would pass the bounds check).
        require(placeCount >= 0 && keyCount >= 0 && stringsLen >= 0) { "Corrupt gazetteer header" }
        val end = HEADER.toLong() + placeCount.toLong() * PLACE_BYTES + keyCount.toLong() * KEY_BYTES + stringsLen
        require(end <= buf.limit()) { "Truncated gazetteer" }
        placesOff = HEADER
        keysOff = placesOff + placeCount * PLACE_BYTES
        stringsOff = keysOff + keyCount * KEY_BYTES
    }

    val size: Int get() = placeCount

    /** A damaged offset or length reads as less text (never beyond the buffer): names are display text, not structure. */
    private fun string(off: Int): String {
        if (off < 0 || off > buf.limit() - stringsOff - 2) return ""
        val p = stringsOff + off
        val len = minOf(buf.getShort(p).toInt() and 0xFFFF, buf.limit() - (p + 2))
        val bytes = ByteArray(len)
        for (i in 0 until len) bytes[i] = buf.get(p + 2 + i)
        return String(bytes, Charsets.UTF_8)
    }

    private fun place(i: Int): GazetteerPlace {
        val p = placesOff + i * PLACE_BYTES
        return GazetteerPlace(
            name = string(buf.getInt(p)),
            lat = buf.getInt(p + 4) / 1e5,
            lon = buf.getInt(p + 8) / 1e5,
            population = buf.getInt(p + 12),
            kind = PlaceKind.entries.getOrElse(buf.get(p + 16).toInt()) { PlaceKind.OTHER },
            country = "" + buf.get(p + 17).toInt().toChar() + buf.get(p + 18).toInt().toChar(),
        )
    }

    private fun keyString(i: Int) = string(buf.getInt(keysOff + i * KEY_BYTES))

    private fun lowerBound(prefix: String): Int {
        var lo = 0
        var hi = keyCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (keyString(mid) < prefix) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /**
     * Places whose name (or alternate, or any word-suffix of those) starts with the folded [query]; at most [limit] after
     * collecting up to [scan] raw key hits. Order: exact, primary-name matches, then larger population first.
     */
    fun search(query: String, limit: Int = 30, scan: Int = 4000): List<GazetteerMatch> {
        val q = Fold.fold(query)
        if (q.length < 2) return emptyList()
        val seen = HashSet<Int>()
        val out = ArrayList<GazetteerMatch>()
        var i = lowerBound(q)
        var n = 0
        while (i < keyCount && n < scan) {
            val key = keyString(i)
            if (!key.startsWith(q)) break
            val idx = buf.getInt(keysOff + i * KEY_BYTES + 4)
            val primary = buf.get(keysOff + i * KEY_BYTES + 8).toInt() == 1
            if (idx < 0 || idx >= placeCount) {
                // Damaged key entry: skip it.
            } else if (seen.add(idx)) {
                val pl = place(idx)
                out += GazetteerMatch(pl, primary, exact = key == q)
            } else if (primary) {
                val j = out.indexOfFirst { it.place.name == place(idx).name && !it.primary }
                if (j >= 0) out[j] = out[j].copy(primary = true, exact = out[j].exact || key == q)
            }
            i++; n++
        }
        return out.sortedWith(
            compareByDescending<GazetteerMatch> { it.exact }
                // A big city under an exonym ("mnichov" -> München) beats small places that merely carry that name.
                .thenByDescending { it.place.population >= BIG_CITY }
                .thenByDescending { it.primary }
                .thenByDescending { it.place.population },
        ).take(limit)
    }

    /** Places of at least [GRID_MIN_POPULATION] inhabitants bucketed in 1 degree cells, built once on first use (thread-safe). */
    private val grid: Map<Long, IntArray> by lazy {
        val m = HashMap<Long, MutableList<Int>>()
        for (i in 0 until placeCount) {
            val p = placesOff + i * PLACE_BYTES
            if (buf.getInt(p + 12) < GRID_MIN_POPULATION) continue
            m.getOrPut(cell(buf.getInt(p + 4) / 1e5, buf.getInt(p + 8) / 1e5)) { ArrayList() }.add(i)
        }
        m.mapValues { it.value.toIntArray() }
    }

    private fun cell(lat: Double, lon: Double): Long = (Math.floor(lat).toLong() shl 20) xor (Math.floor(lon).toLong() and 0xFFFFF)

    /**
     * For each of [targets] the nearest *larger* settlement (population at least [minPopulation], which is raised to
     * [GRID_MIN_POPULATION], and more than the target's own, not the target itself) within [maxM] metres: "near Ostrov"
     * tells the villages of one name apart. Uses a coarse grid of the larger places, so a query touches a handful of
     * cells instead of every place; null where nothing qualifies.
     */
    fun nearestLarger(targets: List<GazetteerPlace>, minPopulation: Int = GRID_MIN_POPULATION, maxM: Double = 80_000.0): List<GazetteerPlace?> {
        val kLat = app.fieldtick.geo.Geo.METERS_PER_DEG_LAT
        val minPop = maxOf(minPopulation, GRID_MIN_POPULATION)
        return targets.map { target ->
            val cosLat = Math.cos(Math.toRadians(target.lat)).coerceAtLeast(0.01)
            val dLatDeg = Math.ceil(maxM / kLat).toInt()
            val dLonDeg = Math.ceil(maxM / (kLat * cosLat)).toInt().coerceAtMost(180)
            val baseLat = Math.floor(target.lat).toInt()
            val baseLon = Math.floor(target.lon).toInt()
            var bestD = Double.MAX_VALUE
            var bestI = -1
            for (la in baseLat - dLatDeg..baseLat + dLatDeg) for (lo in baseLon - dLonDeg..baseLon + dLonDeg) {
                val wrapped = ((lo + 180).mod(360)) - 180
                val ids = grid[cell(la.toDouble(), wrapped.toDouble())] ?: continue
                for (i in ids) {
                    val p = placesOff + i * PLACE_BYTES
                    val pop = buf.getInt(p + 12)
                    if (pop < minPop || pop <= target.population) continue
                    val lat = buf.getInt(p + 4) / 1e5
                    val lon = buf.getInt(p + 8) / 1e5
                    val dLon = (lon - target.lon).let { if (it > 180) it - 360 else if (it < -180) it + 360 else it }
                    val dx = dLon * cosLat * kLat
                    val dy = (lat - target.lat) * kLat
                    val d = Math.sqrt(dx * dx + dy * dy)
                    if (d < bestD && d <= maxM) { bestD = d; bestI = i }
                }
            }
            if (bestI >= 0) place(bestI) else null
        }
    }

    companion object {
        const val MAGIC = 0x46545A47 // "FTGZ"
        const val VERSION = 1
        private const val BIG_CITY = 100_000
        const val GRID_MIN_POPULATION = 10_000
        private const val HEADER = 17
        private const val PLACE_BYTES = 19
        private const val KEY_BYTES = 9

        fun open(bytes: ByteArray): Gazetteer = Gazetteer(ByteBuffer.wrap(bytes))
        fun open(input: InputStream): Gazetteer = open(input.readBytes())
        val EMPTY: Gazetteer by lazy { GazetteerBuilder().build().let { open(it) } }
    }
}

/** Builds the binary file from GeoNames rows. Deterministic: same input rows in the same order give identical bytes. */
class GazetteerBuilder(
    private val countries: Set<String> = emptySet(),
    private val maxAlternates: Int = 8,
) {
    private class Row(val name: String, val alts: List<String>, val lat: Double, val lon: Double, val kind: PlaceKind, val cc: String, val pop: Int)

    private val rows = ArrayList<Row>()

    /** Adds one tab-separated line of a GeoNames dump (`cities1000.txt` or a country file). Returns whether it was kept. */
    fun addGeoNamesLine(line: String): Boolean {
        val f = line.split('\t')
        if (f.size < 15) return false
        val cc = f[8]
        if (countries.isNotEmpty() && cc !in countries) return false
        val kind = kindOf(f[6], f[7], f[14].toIntOrNull() ?: 0) ?: return false
        val lat = f[4].toDoubleOrNull() ?: return false
        val lon = f[5].toDoubleOrNull() ?: return false
        add(f[1], f[3].split(',').filter { it.isNotBlank() }, lat, lon, kind, cc, f[14].toIntOrNull() ?: 0)
        return true
    }

    private fun isLatin(s: String) = s.all { !it.isLetter() || Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN }

    fun add(name: String, alternates: List<String>, lat: Double, lon: Double, kind: PlaceKind, cc: String, population: Int) {
        val primary = Fold.fold(name)
        val alts = alternates.map { it.trim() }
            .filter { it.length >= 2 && Fold.fold(it) != primary && it.any { c -> c.isLetter() } && isLatin(it) }
            .distinctBy { Fold.fold(it) }
            .take(if (population >= 100_000) maxAlternates * 6 else if (population >= 5_000) maxAlternates * 2 else maxAlternates)
        rows += Row(name, alts, lat, lon, kind, cc.padEnd(2, '?').take(2), population.coerceAtLeast(0))
    }

    fun build(): ByteArray {
        val strings = ByteArrayOutputStream()
        val offsets = HashMap<String, Int>()
        fun str(s: String): Int = offsets.getOrPut(s) {
            val off = strings.size()
            val b = s.toByteArray(Charsets.UTF_8).let { if (it.size > 0xFFFF) it.copyOf(0xFFFF) else it }
            strings.write(b.size ushr 8); strings.write(b.size and 0xFF); strings.write(b)
            off
        }
        // Deterministic order: by country, then name, then coordinates.
        val sorted = rows.sortedWith(compareBy<Row>({ it.cc }, { it.name }, { it.lat }, { it.lon }))
        class Key(val text: String, val place: Int, val primary: Boolean)
        val keys = ArrayList<Key>()
        for ((i, r) in sorted.withIndex()) {
            val names = listOf(r.name to true) + r.alts.map { it to false }
            val seen = HashSet<String>()
            for ((n, primary) in names) {
                val folded = Fold.fold(n)
                // The whole name and the suffix starting at each later word.
                var from = 0
                while (from < folded.length) {
                    val key = folded.substring(from)
                    if (key.length >= 2 && seen.add(key)) keys += Key(key, i, primary && from == 0)
                    val sp = folded.indexOf(' ', from)
                    if (sp < 0) break
                    from = sp + 1
                }
            }
        }
        keys.sortWith(compareBy<Key>({ it.text }, { it.place }))
        val placeOffs = sorted.map { str(it.name) }
        val keyOffs = keys.map { str(it.text) }
        val bos = ByteArrayOutputStream()
        val out = DataOutputStream(bos)
        out.writeInt(Gazetteer.MAGIC); out.writeByte(Gazetteer.VERSION)
        out.writeInt(sorted.size); out.writeInt(keys.size); out.writeInt(strings.size())
        for ((i, r) in sorted.withIndex()) {
            out.writeInt(placeOffs[i])
            out.writeInt(Math.round(r.lat * 1e5).toInt()); out.writeInt(Math.round(r.lon * 1e5).toInt())
            out.writeInt(r.pop); out.writeByte(r.kind.ordinal)
            out.writeByte(r.cc[0].code); out.writeByte(r.cc[1].code)
        }
        for ((i, k) in keys.withIndex()) {
            out.writeInt(keyOffs[i]); out.writeInt(k.place); out.writeByte(if (k.primary) 1 else 0)
        }
        strings.writeTo(out)
        out.flush()
        return bos.toByteArray()
    }

    companion object {
        /** GeoNames feature classes/codes worth finding: populated places, mountains/peaks/hills/passes, mines and quarries. */
        fun kindOf(featureClass: String, code: String, population: Int): PlaceKind? = when (featureClass) {
            "P" -> when {
                code == "PPLX" -> null // a section of a populated place (city quarter): too fine
                population >= 100_000 || code == "PPLC" -> PlaceKind.CITY
                population >= 5_000 || code == "PPLA" || code == "PPLA2" -> PlaceKind.TOWN
                else -> PlaceKind.VILLAGE
            }
            "T" -> if (code in setOf("MT", "MTS", "PK", "PKS")) PlaceKind.MOUNTAIN else null
            "S" -> if (code.startsWith("MN") || code == "MNQR") PlaceKind.MINE else null
            else -> null
        }
    }
}
