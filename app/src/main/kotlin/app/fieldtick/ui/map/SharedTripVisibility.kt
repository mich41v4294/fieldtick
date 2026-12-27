package app.fieldtick.ui.map

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Which merged shared trips are hidden on the map (their finds are filtered out). Kept on this device only. */
object SharedTripVisibility {
    private const val FILE = "trip_share"
    private const val KEY = "hidden_trips"
    @Volatile private var state: MutableStateFlow<Set<String>>? = null

    private fun flow(context: Context): MutableStateFlow<Set<String>> = state ?: synchronized(this) {
        state ?: MutableStateFlow(
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty().toSet(),
        ).also { state = it }
    }

    private const val KEY_GROUP = "group_shown"
    @Volatile private var groupState: MutableStateFlow<Boolean>? = null

    private fun groupFlow(context: Context): MutableStateFlow<Boolean> = groupState ?: synchronized(this) {
        groupState ?: MutableStateFlow(
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_GROUP, true),
        ).also { groupState = it }
    }

    /** Master switch of the whole "Shared trips" group: tracks, finds and view-only layers. Default on. */
    fun groupShown(context: Context): StateFlow<Boolean> = groupFlow(context)

    fun setGroupShown(context: Context, shown: Boolean) {
        groupFlow(context).value = shown
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_GROUP, shown).apply()
    }

    fun hidden(context: Context): StateFlow<Set<String>> = flow(context)

    fun setVisible(context: Context, tripUuid: String, visible: Boolean) {
        val f = flow(context)
        val next = if (visible) f.value - tripUuid else f.value + tripUuid
        f.value = next
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putStringSet(KEY, next).apply()
    }
}
