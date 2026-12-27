package app.fieldtick.ui.group

import app.fieldtick.group.Member
import app.fieldtick.group.MemberId
import app.fieldtick.group.Role
import app.fieldtick.groupui.model.GroupPalette

/**
 * The colour every member of one group is shown in (group screens, strip, map markers, coverage, Records, saved results): the same
 * on every phone, never two members in one colour while the palette has room (GroupPalette.assign). Pass the whole roster, also
 * members who left or were removed, so the colours of the others stay put.
 */
fun memberColours(members: Collection<Member>): Map<MemberId, Int> {
    val byHex = members.associateBy { it.id.hex }
    val assigned = GroupPalette.assign(
        memberIds = byHex.keys.toList(),
        chosen = members.associate { it.id.hex to it.colourArgb },
        organizerId = members.filter { it.role == Role.ORGANIZER }.minByOrNull { it.id.hex }?.id?.hex, // several organizers: the same one on every phone
    )
    return assigned.mapNotNull { (hex, c) -> byHex[hex]?.let { it.id to c } }.toMap()
}
