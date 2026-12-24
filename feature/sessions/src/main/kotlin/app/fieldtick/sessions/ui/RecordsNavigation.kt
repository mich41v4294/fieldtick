package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fieldtick.sessions.R

/** The three peer destinations in the records area. */
enum class RecordsDestination { FINDS, SESSIONS, ROCKS }

/**
 * Equal, always-visible navigation between Finds, Sessions and Rocks. The selected destination remains
 * actionable so keyboard, switch-access and TalkBack users get the same navigation semantics as touch users.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordsDestinationSelector(
    selected: RecordsDestination,
    onFinds: () -> Unit,
    onSessions: () -> Unit,
    onRocks: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val destinations = listOf(
        Triple(RecordsDestination.FINDS, R.string.st_records_finds, onFinds),
        Triple(RecordsDestination.SESSIONS, R.string.st_records_sessions, onSessions),
        Triple(RecordsDestination.ROCKS, R.string.st_records_rocks, onRocks),
    )
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        destinations.forEachIndexed { index, (destination, label, onClick) ->
            SegmentedButton(
                selected = selected == destination,
                onClick = onClick,
                shape = SegmentedButtonDefaults.itemShape(index, destinations.size),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                label = {
                    Text(
                        stringResource(label),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}
