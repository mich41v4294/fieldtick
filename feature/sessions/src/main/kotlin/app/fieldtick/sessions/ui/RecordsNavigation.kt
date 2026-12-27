package app.fieldtick.sessions.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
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
 * The Material 3 primary tab row between the Records peers. Each tab root screen renders it under its
 * app bar; the selected tab stays actionable so keyboard, switch-access and TalkBack users get the
 * same navigation semantics as touch users.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordsTabRow(
    selected: RecordsTab,
    onTabSelected: (RecordsTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    PrimaryTabRow(
        selectedTabIndex = selected.ordinal,
        modifier = modifier,
    ) {
        RecordsTab.entries.forEach { tab ->
            Tab(
                selected = selected == tab,
                onClick = { onTabSelected(tab) },
                text = {
                    // Three tabs share the width: past 1.3x the label would be cut ("Sessi…") in a landscape window.
                    app.fieldtick.designsystem.FtCapFontScale(1.3f) {
                        Text(
                            stringResource(tab.label),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        }
    }
}
