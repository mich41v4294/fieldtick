package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.Flow

/** The "Group: <outing>, <n> people" chip of a session in the list. */
@Immutable
data class GroupChipUi(val outingName: String, val people: Int)

/** One person of a group outing with the numbers of their track. Names are display names, never ids. */
@Immutable
data class GroupMemberRecordUi(
    val key: String,
    val name: String,
    val colourArgb: Int,
    val isMe: Boolean,
    val distanceM: Double,
    /** Highest dose rate on the track (µSv/h); null when the member's detector sent none. */
    val maxDoseRateMicroSvH: Double?,
    val durationMs: Long,
    val points: Int,
    /** False while parts of this member's track have not reached this phone yet. */
    val complete: Boolean,
    /** The track as (lat, lon), oldest first, thinned to at most [MAX_TRACK_POINTS] for the map preview; empty for my own (the session has it). */
    val track: List<Pair<Double, Double>> = emptyList(),
) {
    companion object { const val MAX_TRACK_POINTS = 500 }
}

/** A find a group member shared during the outing. */
@Immutable
data class GroupFindRecordUi(
    val uuid: String,
    val memberName: String,
    val colourArgb: Int,
    val isMe: Boolean,
    val name: String,
    val doseRateMicroSvH: Double,
    val timeMs: Long,
    val lat: Double?,
    val lon: Double?,
    /** Already copied into the user's own finds ("Keep"). */
    val kept: Boolean,
)

/** The "Group" section of a session detail: who was there, their numbers, their finds. */
@Immutable
data class GroupOutingRecordUi(
    val outingId: String,
    val groupName: String,
    val outingName: String,
    val startMs: Long,
    val endMs: Long?,
    val members: List<GroupMemberRecordUi>,
    val finds: List<GroupFindRecordUi>,
    /**
     * Every friend's track was compared with a phone in range just now (the outing is running and they are linked). False after the
     * outing or out of range: then nobody can say whether a track is complete, and the screen says so instead of "complete".
     */
    val syncChecked: Boolean = true,
) {
    val incompleteMembers: Int get() = members.count { !it.complete }
}

/** What Records needs from group mode; implemented in the app over `GroupRepository` (this module has no group dependency). */
interface GroupRecordsPort {
    /** Outing id (hex) → chip for every outing this phone knows. */
    fun chips(): Flow<Map<String, GroupChipUi>>
    fun outing(outingId: String): Flow<GroupOutingRecordUi?>

    /** Copies a friend's find into the user's own finds; true when it is there afterwards. */
    suspend fun keepFind(findUuid: String): Boolean
}
