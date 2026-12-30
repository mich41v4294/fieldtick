package app.fieldtick.ui.map

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import app.fieldtick.prefs.KeyValueStore
import android.content.Context

/**
 * Lanes of the running sweep whose far end the user reached, kept with the sweep so progress survives a restart (the coverage
 * itself is recomputed from the surveys; this set only adds the lanes that were walked through but left holes). The entry is
 * tied to the area id and the sweep's start time, so a different or restarted sweep never inherits it.
 */
internal interface PassedLanesStore {
    fun load(areaId: Long, startedAtMs: Long): Set<Int>
    fun save(areaId: Long, startedAtMs: Long, lanes: Set<Int>)
    fun clear()

    data object None : PassedLanesStore {
        override fun load(areaId: Long, startedAtMs: Long): Set<Int> = emptySet()
        override fun save(areaId: Long, startedAtMs: Long, lanes: Set<Int>) = Unit
        override fun clear() = Unit
    }
}

/** [PassedLanesStore] in a small private preferences file (no backup; nothing leaves the phone). */
internal class PrefsPassedLanesStore(private val prefs: KeyValueStore) : PassedLanesStore {
    constructor(context: Context) : this(SharedPreferencesKeyValueStore.open(context, PrefsFiles.SWEEP_PASSED_LANES))


    override fun load(areaId: Long, startedAtMs: Long): Set<Int> {
        if (prefs.getLong(AREA, -1L) != areaId || prefs.getLong(SINCE, -1L) != startedAtMs) return emptySet()
        return prefs.getString(LANES).orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toSet()
    }

    override fun save(areaId: Long, startedAtMs: Long, lanes: Set<Int>) {
        prefs.edit {
            putLong(AREA, areaId)
            putLong(SINCE, startedAtMs)
            putString(LANES, lanes.sorted().joinToString(","))
        }
    }

    override fun clear() {
        prefs.clear()
    }

    private companion object {
        const val AREA = "area"
        const val SINCE = "since"
        const val LANES = "lanes"
    }
}
