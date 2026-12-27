package app.fieldtick.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.fieldtick.groupui.R as G
import app.fieldtick.map.GeoMath
import app.fieldtick.map.GroupMapAlarm
import app.fieldtick.map.GroupMapFind
import app.fieldtick.map.GroupMapMember
import app.fieldtick.map.GroupMapState
import app.fieldtick.map.LatLon
import app.fieldtick.map.MemberFreshness
import app.fieldtick.map.ui.GroupMapPlugin
import kotlin.math.roundToInt
import app.fieldtick.designsystem.FtTonalButton

/** What the group callout can navigate to. The generic Navigate-to (coverage-nav) takes this; until then the host decides. */
sealed interface GroupNavTarget {
    data class Member(val memberId: String) : GroupNavTarget
    data class Find(val findId: String) : GroupNavTarget
}

/** A tapped group marker. */
sealed interface GroupSelection {
    data class OfMember(val id: String) : GroupSelection
    data class OfFind(val id: String) : GroupSelection
    data class OfAlarm(val id: String) : GroupSelection
}

class GroupMapActions(
    /** Hook: "Navigate to" a member (live) or a shared find. coverage-nav's Navigate-to plugs in here. */
    val onNavigate: (GroupNavTarget) -> Unit = {},
    /** Copies a friend's find into my finds (private, with the origin badge). */
    val onKeepFind: (findId: String) -> Unit = {},
    /** Photos of friends' finds (small preview, "Get full photo"). */
    val blobs: app.fieldtick.ui.group.GroupBlobApi = app.fieldtick.ui.group.NoGroupBlobs,
)

/** The plugin kept in sync with [state]; taps are reported through [onSelect]. */
@Composable
internal fun rememberGroupPlugin(state: GroupMapState, visible: Boolean, onSelect: (GroupSelection?) -> Unit): GroupMapPlugin {
    val plugin = remember { GroupMapPlugin() }
    plugin.applyState(state)
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    SideEffect {
        plugin.density = density
        plugin.visible = visible
        plugin.onMemberTap = { onSelect(GroupSelection.OfMember(it)) }
        plugin.onFindTap = { onSelect(GroupSelection.OfFind(it)) }
        plugin.onAlarmTap = { onSelect(GroupSelection.OfAlarm(it)) }
    }
    LaunchedEffect(plugin, state) { plugin.update(state) }
    return plugin
}

/** Callout of a tapped member, find or alarm marker, with "Navigate to" and, for finds, "Keep". */
@Composable
internal fun GroupCallout(
    selection: GroupSelection,
    state: GroupMapState,
    me: LatLon?,
    actions: GroupMapActions,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // In the map's bottom stack, aligned with the find callout and the navigate card (8 dp in from the stack's edge).
    Surface(modifier.fillMaxWidth().padding(horizontal = 8.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 3.dp) {
        Column(Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // The selected member, find or alarm can disappear (left, deleted, made Private): close the callout then, as an effect
            // (never by changing state while composing).
            val shown = when (selection) {
                is GroupSelection.OfMember -> state.members.firstOrNull { it.id == selection.id }?.let { MemberBody(it, state, me, actions); true } ?: false
                is GroupSelection.OfFind -> state.finds.firstOrNull { it.id == selection.id }?.let { FindBody(it, me, actions); true } ?: false
                is GroupSelection.OfAlarm -> state.alarms.firstOrNull { it.id == selection.id }?.let { AlarmBody(it, me, actions); true } ?: false
            }
            if (!shown) LaunchedEffect(selection) { onClose() }
            FtTonalButton(onClick = onClose) { Text(stringResource(G.string.ft_grp_callout_close)) }
        }
    }
}

@Composable
private fun distanceText(me: LatLon?, lat: Double, lon: Double): String? {
    me ?: return null
    val d = GeoMath.distanceMeters(me.lat, me.lon, lat, lon)
    val b = GeoMath.bearingDeg(me.lat, me.lon, lat, lon)
    val dist = if (d >= 1000) stringResource(G.string.ft_grp_dist_km, d / 1000.0) else stringResource(G.string.ft_grp_dist_m, d.roundToInt())
    val points = androidx.compose.ui.res.stringArrayResource(G.array.ft_grp_compass)
    return "$dist ${points[((b % 360 + 360) % 360 / 45.0).roundToInt() % 8]}"
}

@Composable
private fun MemberBody(m: GroupMapMember, s: GroupMapState, me: LatLon?, a: GroupMapActions) {
    Text(m.name, style = MaterialTheme.typography.titleMedium)
    val fresh = MemberFreshness.of(m.lastHeardMs, s.nowMs)
    val seen = when {
        m.lastHeardMs == null -> stringResource(G.string.ft_grp_not_heard)
        fresh == MemberFreshness.LIVE -> stringResource(G.string.ft_grp_live)
        else -> stringResource(G.string.ft_grp_last_seen, androidx.compose.ui.res.pluralStringResource(G.plurals.ft_grp_ago_min, ((s.nowMs - m.lastHeardMs!!) / 60_000).toInt().coerceAtLeast(1), ((s.nowMs - m.lastHeardMs!!) / 60_000).toInt().coerceAtLeast(1)))
    }
    val parts = listOfNotNull(
        seen,
        distanceText(me, m.lat, m.lon),
        m.doseMicroSvH?.let { stringResource(G.string.ft_grp_callout_dose, it) },
        m.batteryPct?.let { stringResource(G.string.ft_grp_battery, it) },
    )
    Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
    // A split group: this friend is on the group's other running outing (their marker is square).
    m.outingName?.let {
        Text(stringResource(app.fieldtick.R.string.ft_grpmap_on_outing, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { a.onNavigate(GroupNavTarget.Member(m.id)) }, modifier = Modifier.weight(1f)) { Text(stringResource(G.string.ft_grp_callout_navigate)) }
        ShareLocationButton(m.lat, m.lon, m.name, Modifier.weight(1f))
    }
}

/** "Share location" for a friend's position or find: asks exact or approximate first (it is somebody else's place). */
@Composable
private fun ShareLocationButton(lat: Double, lon: Double, name: String, modifier: Modifier = Modifier) {
    val share = app.fieldtick.ui.location.LocalShareLocation.current
    FilledTonalButton(
        onClick = { share(app.fieldtick.ui.location.ShareLocationRequest(lat, lon, name.ifBlank { null }, app.fieldtick.ui.location.LocationPrivacy.FIND_PRIVATE)) },
        modifier = modifier,
    ) { Text(stringResource(app.fieldtick.R.string.geo_share_title)) }
}

@Composable
private fun FindBody(f: GroupMapFind, me: LatLon?, a: GroupMapActions) {
    Text(f.title.ifBlank { stringResource(G.string.ft_grp_callout_find) }, style = MaterialTheme.typography.titleMedium)
    val parts = listOfNotNull(
        stringResource(G.string.ft_grp_callout_found_by, f.memberName),
        f.doseMicroSvH?.let { stringResource(G.string.ft_grp_callout_dose, it) },
        distanceText(me, f.lat, f.lon),
    )
    Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
    GroupPhotoBlock(f, a.blobs)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { a.onNavigate(GroupNavTarget.Find(f.id)) }, modifier = Modifier.weight(1f)) { Text(stringResource(G.string.ft_grp_callout_navigate)) }
        FilledTonalButton(onClick = { a.onKeepFind(f.id) }, enabled = !f.kept, modifier = Modifier.weight(1f)) {
            Text(stringResource(if (f.kept) G.string.ft_grp_callout_kept else G.string.ft_grp_callout_keep))
        }
    }
    ShareLocationButton(f.lat, f.lon, f.title, Modifier.fillMaxWidth())
    Text(stringResource(G.string.ft_grp_callout_keep_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun AlarmBody(al: GroupMapAlarm, me: LatLon?, a: GroupMapActions) {
    Text(stringResource(G.string.ft_grp_callout_alarm_title, al.memberName), style = MaterialTheme.typography.titleMedium)
    Text(listOfNotNull(al.label, distanceText(me, al.lat, al.lon)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
    Button(onClick = { a.onNavigate(GroupNavTarget.Member(al.memberId)) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(G.string.ft_grp_callout_navigate)) }
}

/** Where the camera goes when the map is opened for one member (Group screen, the strip, a chip): pure, so it is unit-tested. */
internal object GroupMapFraming {
    /** Me and the member both in view when we are within this distance of each other; else the member alone. */
    const val TOGETHER_MAX_M = 5_000.0
    /** Room around a member shown alone (about a street block each way). */
    const val ALONE_MARGIN_M = 150.0
    /** How long the map waits for the position of a member it was opened for before it says it has none. */
    const val WAIT_MS = 5_000L

    fun memberBounds(member: LatLon, me: LatLon?): app.fieldtick.map.GeoBounds {
        val both = me?.takeIf { it.isValid }?.let { app.fieldtick.map.GeoBounds.of(listOf(it, member)) }
        return if (both != null && both.widthMeters < TOGETHER_MAX_M && both.heightMeters < TOGETHER_MAX_M) both.expandedBy(40.0)
        else app.fieldtick.map.GeoBounds(member.lat, member.lon, member.lat, member.lon).expandedBy(ALONE_MARGIN_M)
    }
}
