package app.fieldtick.sessions.model

import androidx.compose.runtime.Immutable

/**
 * Who is in a share of a group outing's data. Names are display names (never ids); the sheet shows
 * "Included: you, Jana · Left out: Petr (hasn't allowed public sharing)". [includedOthers] excludes the user.
 */
@Immutable
data class GroupShareLines(
    val includedOthers: List<String>,
    val leftOut: List<String>,
    /** Finds of included members that stay out because their owner did not mark them as shareable (public destinations only). */
    val leftOutFinds: Int = 0,
) {
    val isEmpty: Boolean get() = includedOthers.isEmpty() && leftOut.isEmpty() && leftOutFinds == 0
}

/** What a session of a group outing tells the share sheets: the line for private (everyone) and for public destinations. */
@Immutable
data class GroupShareUi(val outingName: String, val privateLines: GroupShareLines, val publicLines: GroupShareLines)

/** A kept find that came from a friend: public destinations (Žhavá místa, cards, public exports) need that friend's consent. */
@Immutable
data class FindGroupShareUi(val memberName: String, val publicAllowed: Boolean)
