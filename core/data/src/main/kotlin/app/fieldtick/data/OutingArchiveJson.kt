package app.fieldtick.data

import app.fieldtick.model.board.ArchivedCoverage
import app.fieldtick.model.board.ArchivedFind
import app.fieldtick.model.board.ArchivedMember
import app.fieldtick.model.board.ArchivedTrack
import app.fieldtick.model.board.OutingArchive
import org.json.JSONArray
import org.json.JSONObject

/** JSON form of an [OutingArchive] (tolerant reader: unknown fields are ignored, missing optional ones default). The private list is never written. */
object OutingArchiveJson {
    /** The real document nests three levels (root, list, item). */
    private const val MAX_DEPTH = 6

    fun encode(a: OutingArchive): String = JSONObject()
        .put("v", OutingArchive.VERSION)
        .put("outing", a.outingKey).put("group", a.groupKey).put("groupName", a.groupName).put("name", a.outingName)
        .put("start", a.startMs).put("end", a.endMs ?: JSONObject.NULL).put("saved", a.savedAtMs)
        .put("members", JSONArray(a.members.map { JSONObject().put("k", it.key).put("n", it.name).put("c", it.colourArgb).put("d", it.hasDetector).put("me", it.isMe).put("pub", it.allowsPublicSharing) }))
        .put(
            "finds",
            JSONArray(
                a.finds.map {
                    JSONObject().put("u", it.uuid).put("k", it.memberKey).put("t", it.tMs).put("la", it.latE7 ?: JSONObject.NULL).put("lo", it.lonE7 ?: JSONObject.NULL)
                        .put("n", it.name).put("d", it.doseNSvH).put("r", it.ratioMilli ?: JSONObject.NULL).put("p", it.publishable)
                },
            ),
        )
        .put(
            "tracks",
            JSONArray(a.tracks.map { JSONObject().put("k", it.memberKey).put("m", finite(it.distanceM)).put("ms", it.durationMs).put("p", it.points).put("d", it.maxDoseNSvH ?: JSONObject.NULL) }),
        )
        .put("coverage", JSONArray(a.coverage.map { JSONObject().put("k", it.memberKey).put("c", it.cells).put("a", finite(it.areaM2)) }))
        .toString()

    /** org.json refuses NaN and infinities (the whole archive would fail to save): such a total reads as 0. */
    private fun finite(v: Double): Double = if (v.isFinite()) v else 0.0

    fun decode(json: String): OutingArchive {
        val o = JsonGuard.parseObject(json, MAX_DEPTH)
        fun optInt(j: JSONObject, k: String): Int? = if (j.isNull(k)) null else j.getInt(k)
        fun optLong(j: JSONObject, k: String): Long? = if (j.isNull(k)) null else j.getLong(k)
        fun <T> list(k: String, f: (JSONObject) -> T): List<T> = o.optJSONArray(k)?.let { arr -> (0 until arr.length()).map { f(arr.getJSONObject(it)) } }.orEmpty()
        return OutingArchive(
            outingKey = o.getString("outing"), groupKey = o.getString("group"), groupName = o.optString("groupName"), outingName = o.optString("name"),
            startMs = o.getLong("start"), endMs = optLong(o, "end"), savedAtMs = o.optLong("saved"),
            members = list("members") { ArchivedMember(it.getString("k"), it.optString("n"), it.optInt("c"), it.optBoolean("d"), it.optBoolean("me"), it.optBoolean("pub", false)) },
            finds = list("finds") {
                ArchivedFind(it.getString("u"), it.getString("k"), it.optLong("t"), optInt(it, "la"), optInt(it, "lo"), it.optString("n"), it.optLong("d"), optInt(it, "r"), it.optBoolean("p", false))
            },
            tracks = list("tracks") { ArchivedTrack(it.getString("k"), it.optDouble("m"), it.optLong("ms"), it.optInt("p"), optLong(it, "d")) },
            coverage = list("coverage") { ArchivedCoverage(it.getString("k"), it.optInt("c"), it.optDouble("a")) },
        )
    }
}
