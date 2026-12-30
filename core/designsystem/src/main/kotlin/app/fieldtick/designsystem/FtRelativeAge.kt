package app.fieldtick.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

/**
 * The one rule for "how long ago" texts (community layers, group members and sync, map member card):
 * under a minute "just now", then whole minutes up to 59, whole hours up to 23, then whole days.
 */
sealed interface FtAge {
    data object Now : FtAge
    data class Minutes(val n: Int) : FtAge
    data class Hours(val n: Int) : FtAge
    data class Days(val n: Int) : FtAge

    companion object {
        private const val MINUTE_MS = 60_000L
        private const val HOUR_MS = 60 * MINUTE_MS
        private const val DAY_MS = 24 * HOUR_MS

        /** [elapsedMs] since the event; a negative value (clock skew) counts as zero. */
        fun of(elapsedMs: Long): FtAge {
            val d = elapsedMs.coerceAtLeast(0L)
            return when {
                d < MINUTE_MS -> Now
                d < HOUR_MS -> Minutes((d / MINUTE_MS).toInt())
                d < DAY_MS -> Hours((d / HOUR_MS).toInt())
                else -> Days((d / DAY_MS).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
        }
    }
}

/** "just now", "12 min ago", "3 h ago", "5 days ago" (cs/sk with their own plural forms), numbers joined to the unit by a no-break space. */
@Composable
fun ftAgoText(thenMs: Long, nowMs: Long): String = when (val a = FtAge.of(nowMs - thenMs)) {
    FtAge.Now -> stringResource(R.string.ft_ds_ago_now)
    is FtAge.Minutes -> pluralStringResource(R.plurals.ft_ds_ago_min, a.n, a.n)
    is FtAge.Hours -> pluralStringResource(R.plurals.ft_ds_ago_h, a.n, a.n)
    is FtAge.Days -> pluralStringResource(R.plurals.ft_ds_ago_d, a.n, a.n)
}
