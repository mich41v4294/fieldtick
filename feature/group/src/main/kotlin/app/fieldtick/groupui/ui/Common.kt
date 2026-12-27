@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package app.fieldtick.groupui.ui

import app.fieldtick.designsystem.FtSnackbarHost
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fieldtick.designsystem.FtBarSize
import app.fieldtick.designsystem.FtScreenScaffold
import app.fieldtick.designsystem.LocalNowWallMs
import app.fieldtick.groupui.R
import app.fieldtick.groupui.model.Freshness
import app.fieldtick.groupui.model.GroupFormat
import app.fieldtick.groupui.model.MemberStanding
import app.fieldtick.groupui.model.MemberUi
import app.fieldtick.groupui.model.SyncUi
import kotlin.math.roundToInt

@Composable
internal fun nowMs(): Long = LocalNowWallMs.current ?: System.currentTimeMillis()

/** Standard screen frame (design system): collapsing expressive app bar, back arrow, snackbar host. */
@Composable
internal fun GroupScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState? = null,
    actions: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    FtScreenScaffold(
        title = title,
        modifier = modifier.fillMaxSize(),
        onBack = onBack,
        barSize = FtBarSize.Large,
        actions = { actions() },
        snackbarHost = { snackbar?.let { FtSnackbarHost(it) } },
        // group names are the user's own and can be long ("Pozvánka do skupiny …"): two lines, then "…"
        titleMaxLines = 2,
        content = content,
    )
}

/** How a member is described in one line: "Live", "Last seen 4 min ago", "Not heard yet". */
@Composable
internal fun lastSeenText(member: MemberUi, now: Long = nowMs()): String {
    if (member.isMe) return stringResource(R.string.ft_grp_you)
    if (member.standing == MemberStanding.LEFT) return stringResource(R.string.ft_grp_member_left)
    if (member.standing == MemberStanding.REMOVED) return stringResource(R.string.ft_grp_member_removed)
    val heard = member.lastHeardMs ?: return stringResource(R.string.ft_grp_not_heard)
    return when (GroupFormat.freshness(heard, now)) {
        Freshness.LIVE -> stringResource(R.string.ft_grp_live)
        else -> stringResource(R.string.ft_grp_last_seen, ageText(heard, now))
    }
}

@Composable
internal fun ageText(heardMs: Long, now: Long): String {
    val min = GroupFormat.ageMinutes(heardMs, now).toInt()
    return when {
        min < 60 -> pluralStringResource(R.plurals.ft_grp_ago_min, min.coerceAtLeast(1), min.coerceAtLeast(1))
        min < 24 * 60 -> (min / 60).let { pluralStringResource(R.plurals.ft_grp_ago_h, it, it) }
        else -> (min / (24 * 60)).let { pluralStringResource(R.plurals.ft_grp_ago_d, it, it) }
    }
}

/** The calm one-line sync status ("Synced with 2 of 3", "Catching up 120 events", ...). */
@Composable
internal fun syncText(sync: SyncUi): String = when {
    sync.otherMembers == 0 -> stringResource(R.string.ft_grp_sync_alone)
    sync.pendingEvents > 0 && sync.reachableMembers > 0 ->
        pluralStringResource(R.plurals.ft_grp_sync_catching_up, sync.pendingEvents, sync.pendingEvents)
    sync.reachableMembers == 0 -> stringResource(R.string.ft_grp_sync_nobody)
    else -> stringResource(R.string.ft_grp_sync_some, sync.reachableMembers, sync.otherMembers)
}

/** Disc in the member's colour with the initial; the ring pattern also encodes freshness (solid / dashed / dotted + faded). */
@Composable
internal fun MemberAvatar(member: MemberUi, freshness: Freshness, modifier: Modifier = Modifier, size: Dp = 40.dp, describe: Boolean = true) {
    val fill = Color(member.colourArgb)
    val text = if (fill.luminance() > 0.5f) Color(0xFF1B1B1B) else Color.White
    val ringColour = MaterialTheme.colorScheme.onSurface
    val a11y = if (describe) {
        val fresh = when (freshness) {
            Freshness.LIVE -> stringResource(R.string.ft_grp_live)
            Freshness.STALE -> stringResource(R.string.ft_grp_stale)
            Freshness.OFFLINE -> stringResource(R.string.ft_grp_offline)
        }
        "${member.name}, $fresh"
    } else null
    Box(
        modifier = modifier.size(size).let { if (a11y != null) it.semantics { contentDescription = a11y } else it.clearAndSetSemantics { } },
        contentAlignment = Alignment.Center,
    ) {
        val shape = if (member.isMe) MaterialShapes.Cookie9Sided.toShape() else MaterialShapes.Clover4Leaf.toShape()
        Canvas(Modifier.size(size)) {
            val stroke = 2.dp.toPx()
            val inner = androidx.compose.ui.geometry.Size(this.size.width - 2 * stroke, this.size.height - 2 * stroke)
            val outline = shape.createOutline(inner, layoutDirection, this)
            val effect = when (freshness) {
                Freshness.LIVE -> null
                Freshness.STALE -> PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
                Freshness.OFFLINE -> PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 4.dp.toPx()))
            }
            translate(stroke, stroke) {
                val path = (outline as? Outline.Generic)?.path
                if (path != null) {
                    drawPath(path, fill.copy(alpha = if (freshness == Freshness.OFFLINE) 0.45f else 1f))
                    drawPath(path, ringColour, style = Stroke(width = stroke, pathEffect = effect))
                }
            }
        }
        Text(
            member.initial,
            color = text,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.42f).sp,
            modifier = Modifier.alpha(if (freshness == Freshness.OFFLINE) 0.8f else 1f),
        )
    }
}

@Composable
internal fun InfoCard(modifier: Modifier = Modifier, container: Color = MaterialTheme.colorScheme.surfaceContainerHigh, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = container),
    ) { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } }
}

@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(horizontal = 4.dp, vertical = 8.dp).semantics { contentDescription = text },
    )
}

/** "320 m" / "1.2 km" and a compass word, for "Navigate" and the members strip. */
@Composable
internal fun distanceBearingText(m: MemberUi): String? {
    val d = m.distanceM ?: return null
    val dist = if (d >= 1000) stringResource(R.string.ft_grp_dist_km, d / 1000.0) else stringResource(R.string.ft_grp_dist_m, d.roundToInt())
    val b = m.bearingDeg ?: return dist
    val points = stringArrayResource(R.array.ft_grp_compass)
    return "$dist ${points[GroupFormat.compassPoint(b)]}"
}
