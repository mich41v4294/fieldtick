package app.fieldtick.sessions.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.fieldtick.designsystem.FtTab
import app.fieldtick.designsystem.FtTabRow
import app.fieldtick.sessions.R

/**
 * The peer tabs of the Records destination, in display order. One bottom-bar destination hosts all
 * three; switching tabs keeps every tab's state (each list is a peer, not a replacement).
 */
enum class RecordsTab { SESSIONS, ROCKS, FINDS }

private val RecordsTab.label: Int
    get() = when (this) {
        RecordsTab.SESSIONS -> R.string.st_records_sessions
        RecordsTab.ROCKS -> R.string.st_records_rocks
        RecordsTab.FINDS -> R.string.st_records_finds
    }

/**
 * The tab row between the Records peers ([FtTabRow]). Each tab root screen renders it under its app bar; the selected
 * tab stays actionable so keyboard, switch-access and TalkBack users get the same navigation semantics as touch users.
 */
@Composable
fun RecordsTabRow(
    selected: RecordsTab,
    onTabSelected: (RecordsTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    FtTabRow(
        tabs = RecordsTab.entries.map { FtTab(stringResource(it.label)) },
        selectedIndex = selected.ordinal,
        onSelect = { onTabSelected(RecordsTab.entries[it]) },
        modifier = modifier,
    )
}
