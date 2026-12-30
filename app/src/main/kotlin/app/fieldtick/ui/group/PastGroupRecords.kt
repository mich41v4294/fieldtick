package app.fieldtick.ui.group

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.KeyValueStore
import android.content.Context
import app.fieldtick.groupui.model.PastReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/** The answer to "Delete friends' data from this group?". [DELETED] = done (only the leaderboards are left). */
enum class PastDecision { KEEP, DELETE, DELETED }

/** One past group's answer, by its pseudonymous [groupKey]; [groupHex] is null once the group's data is gone. */
data class PastGroupRecord(val groupKey: String, val groupHex: String?, val name: String, val reason: PastReason, val decision: PastDecision)

/** Where the answers live. */
interface PastGroupRecords {
    val records: StateFlow<Map<String, PastGroupRecord>>
    fun put(r: PastGroupRecord)

    /** Drops the answer for [groupKey]: I am a working member of that group again (invited back after a leave). */
    fun forget(groupKey: String)
}

class InMemoryPastGroupRecords : PastGroupRecords {
    override val records = MutableStateFlow<Map<String, PastGroupRecord>>(emptyMap())
    override fun put(r: PastGroupRecord) = records.update { it + (r.groupKey to r) }
    override fun forget(groupKey: String) = records.update { it - groupKey }
}

/**
 * In app preferences (never in backups, excluded from device transfer). Group data itself: a purge of group data (restore,
 * lost identity) clears it with [clear].
 */
class PrefsPastGroupRecords(private val prefs: KeyValueStore) : PastGroupRecords {
    constructor(context: Context) : this(SharedPreferencesKeyValueStore.open(context, PrefsFiles.GROUP_PAST))

    override val records = MutableStateFlow(load())

    private fun load(): Map<String, PastGroupRecord> = prefs.all().mapNotNull { (k, v) ->
        runCatching {
            val o = JSONObject(v as String)
            k to PastGroupRecord(
                k, o.optString("g").takeIf { it.isNotEmpty() }, o.optString("n"),
                PastReason.valueOf(o.optString("r", PastReason.UNKNOWN.name)), PastDecision.valueOf(o.getString("d")),
            )
        }.getOrNull()
    }.toMap()

    override fun put(r: PastGroupRecord) {
        // Once deleted, the raw group id is not kept (the pseudonymous key is enough for the leaderboards).
        val stored = if (r.decision == PastDecision.DELETED) r.copy(groupHex = null) else r
        prefs.edit { putString(r.groupKey, JSONObject().put("g", stored.groupHex.orEmpty()).put("n", r.name).put("r", r.reason.name).put("d", r.decision.name).toString()) }
        records.update { it + (r.groupKey to stored) }
    }

    override fun forget(groupKey: String) {
        if (!records.value.containsKey(groupKey)) return
        prefs.remove(groupKey)
        records.update { it - groupKey }
    }

    companion object {
        fun clear(context: Context) { SharedPreferencesKeyValueStore.open(context, PrefsFiles.GROUP_PAST).clear(commit = true) }
    }
}
