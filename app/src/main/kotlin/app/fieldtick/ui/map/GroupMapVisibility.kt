package app.fieldtick.ui.map

import app.fieldtick.prefs.SharedPreferencesKeyValueStore
import app.fieldtick.prefs.PrefsFiles
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What of the group's outing the Map draws: the master "Group" switch and the members switched off one by one in the
 * layers sheet. Kept on this device only, in its own small preferences file (member ids are opaque and meaningless after the
 * outing, so this is deliberately not a setting: nothing in the settings export or documents).
 */
object GroupMapVisibility {
    private const val KEY_SHOWN = "shown"
    private const val KEY_HIDDEN = "hidden_members"
    private const val MAX_HIDDEN = 64
    @Volatile private var shownState: MutableStateFlow<Boolean>? = null
    @Volatile private var hiddenState: MutableStateFlow<Set<String>>? = null

    private fun prefs(context: Context) = SharedPreferencesKeyValueStore.open(context, PrefsFiles.GROUP_MAP)

    private fun shownFlow(context: Context): MutableStateFlow<Boolean> = shownState ?: synchronized(this) {
        shownState ?: MutableStateFlow(prefs(context).getBoolean(KEY_SHOWN, true)).also { shownState = it }
    }

    private fun hiddenFlow(context: Context): MutableStateFlow<Set<String>> = hiddenState ?: synchronized(this) {
        hiddenState ?: MutableStateFlow(prefs(context).getStringSet(KEY_HIDDEN)).also { hiddenState = it }
    }

    /** Master switch of the whole group overlay (members, tracks, finds, alarms). Default on. */
    fun shown(context: Context): StateFlow<Boolean> = shownFlow(context)

    fun setShown(context: Context, shown: Boolean) {
        shownFlow(context).value = shown
        prefs(context).edit { putBoolean(KEY_SHOWN, shown) }
    }

    /** Ids of members switched off. */
    fun hidden(context: Context): StateFlow<Set<String>> = hiddenFlow(context)

    fun setMemberVisible(context: Context, memberId: String, visible: Boolean) {
        val f = hiddenFlow(context)
        // Bounded: ids of long-gone outings must not pile up for ever (oldest-inserted ids are dropped first).
        val next = if (visible) f.value - memberId else (f.value + memberId).let { if (it.size > MAX_HIDDEN) it.drop(it.size - MAX_HIDDEN).toSet() else it }
        f.value = next
        prefs(context).edit { putStringSet(KEY_HIDDEN, next) }
    }
}
