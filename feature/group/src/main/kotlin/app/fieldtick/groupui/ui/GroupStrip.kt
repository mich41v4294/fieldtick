@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.Freshness
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.GroupStripUi
import app.fieldtick.groupui.model.MemberUi

/**
 * The "Group" strip of the Live screen (design 5.4): member chips (colour, initial, freshness ring, distance), at most
 * [MAX_CHIPS] with "+n"; tapping a chip shows that member on the map; the header opens the group. Collapsible.
 */
@Composable
fun GroupStrip(
    strip: GroupStripUi,
    onOpenMember: (memberId: String) -> Unit,
    onOpenGroup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var collapsed by rememberSaveable { mutableStateOf(false) }
    val now = nowMs()
    val others = strip.members.filter { !it.isMe && it.active }
    val shown = others.take(MAX_CHIPS)
    val extra = others.size - shown.size
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).clickable { collapsed = !collapsed }
                    .semantics { role = Role.Button },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Column(Modifier.weight(1f)) {
                    Text(strip.groupName, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // wraps at large font scales (2.0 clipped it to half a sentence that ran into the line below)
                    Text(syncText(strip.sync), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Icon(
                    if (collapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    contentDescription = stringResource(if (collapsed) R.string.ft_grp_strip_expand else R.string.ft_grp_strip_collapse),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            if (!collapsed) {
                if (shown.isEmpty()) {
                    Text(
                        stringResource(R.string.ft_grp_strip_alone), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.padding(top = 4.dp),
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        items(shown, key = { it.id }) { m -> Chip(m, now) { onOpenMember(m.id) } }
                        if (extra > 0) item {
                            Surface(
                                shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp, minWidth = 48.dp).clickable(onClick = onOpenGroup)
                                    .semantics { role = Role.Button },
                            ) {
                                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.ft_grp_strip_more, extra), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Chip(m: MemberUi, now: Long, onClick: () -> Unit) {
    val fresh = GroupFormat.freshness(m.lastHeardMs, now)
    val dist = distanceBearingText(m)
    val seen = lastSeenText(m, now)
    val onOuting = m.outingName?.let { stringResource(R.string.ft_grp_member_on_outing, it) }
    val desc = listOfNotNull(m.name, seen, dist, onOuting).joinToString(", ")
    Surface(
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.defaultMinSize(minHeight = 48.dp).clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { role = Role.Button; contentDescription = desc },
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MemberAvatar(m, fresh, size = 32.dp, describe = false)
            Column {
                Text(m.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(dist, shortAge(m, now)).joinToString(" · ").ifEmpty { seen }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                // a split group: this friend is on the group's other outing
                onOuting?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
            }
        }
    }
}

const val MAX_CHIPS = 6

/** "55 min" / "2 h" for a member who is not live (so the chip never ends in a cut-off "Last seen"); null when live or never heard. */
@Composable
private fun shortAge(m: MemberUi, now: Long): String? {
    if (m.isMe) return null
    val heard = m.lastHeardMs ?: return null
    if (GroupFormat.freshness(heard, now) == Freshness.LIVE) return null
    return ageText(heard, now)
}
