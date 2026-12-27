package app.fieldtick.settings.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtEmptyState
import app.fieldtick.model.SearchEntry
import app.fieldtick.settings.R
import app.fieldtick.settings.SettingsDestination
import app.fieldtick.settings.components.NavRow
import app.fieldtick.settings.components.RowIcon
import app.fieldtick.settings.components.SettingsSearchFocus
import app.fieldtick.settings.components.group

/** Where a search result leads: the page title of the registry (`screen[1]`) to the destination that shows it. */
object SettingsSearchTargets {
    /** The personal dose log is a Records page, opened through a callback rather than a [SettingsDestination]. */
    const val DOSE_LOG_PAGE = "ft_dl_title"

    /** The Group page is drawn by another module with its own list: no row to scroll to there. */
    const val GROUP_PAGE = "ft_grp_title"

    fun destination(pageRes: String): SettingsDestination? = when (pageRes) {
        "alarms_title" -> SettingsDestination.ALARMS
        "sound_title" -> SettingsDestination.SOUND
        "display_title" -> SettingsDestination.DISPLAY
        "watch_title" -> SettingsDestination.WATCH
        "map_title" -> SettingsDestination.MAP
        "sharing_title" -> SettingsDestination.SHARING
        "privacy_title" -> SettingsDestination.PRIVACY
        "backup_title" -> SettingsDestination.BACKUP
        "device_title" -> SettingsDestination.DEVICE
        "integrations_title" -> SettingsDestination.INTEGRATIONS
        GROUP_PAGE -> SettingsDestination.GROUP
        "settings_printers_title" -> SettingsDestination.PRINTERS
        "settings_notifications_title" -> SettingsDestination.NOTIFICATIONS
        "diag_title" -> SettingsDestination.DIAGNOSTICS
        "setup_title" -> SettingsDestination.PERMISSIONS
        "about_title" -> SettingsDestination.ABOUT
        else -> null
    }

    /** The entries that can be opened from this screen (the dose log needs its callback). */
    fun openable(entries: List<SearchEntry>, doseLogAvailable: Boolean): List<SearchEntry> =
        entries.filter { if (it.pageRes == DOSE_LOG_PAGE) doseLogAvailable else destination(it.pageRes) != null }

    /**
     * Opens [entry]: asks the page to scroll to and highlight the row (settings only), then navigates.
     * Returns false when there is nowhere to go.
     */
    fun open(entry: SearchEntry, navigate: (SettingsDestination) -> Unit, openDoseLog: (() -> Unit)?): Boolean {
        if (entry.pageRes == DOSE_LOG_PAGE) {
            openDoseLog?.invoke() ?: return false
            return true
        }
        val destination = destination(entry.pageRes) ?: return false
        if (!entry.isPage && entry.pageRes != GROUP_PAGE) SettingsSearchFocus.request(entry.title)
        navigate(destination)
        return true
    }
}

const val SEARCH_FIELD_TAG = "settings_search_field"

@Composable
internal fun SettingsSearchField(query: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val keyboard = LocalSoftwareKeyboardController.current
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth().testTag(SEARCH_FIELD_TAG),
        placeholder = { Text(stringResource(R.string.search_hint)) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { onChange("") }) {
                Icon(Icons.Rounded.Close, stringResource(R.string.search_clear))
            }
        },
        singleLine = true,
        shape = CircleShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** The results of a search as one list, or the empty state. The count is a polite live region, so it is announced as the user types. */
internal fun LazyListScope.searchResults(query: String, hits: List<SearchEntry>, onOpen: (SearchEntry) -> Unit) {
    if (hits.isEmpty()) {
        item(key = "search_empty") {
            FtEmptyState(
                title = stringResource(R.string.search_no_match, query.trim()),
                message = stringResource(R.string.search_no_match_hint),
                icon = Icons.Rounded.SearchOff,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        return
    }
    item(key = "search_count") {
        Text(
            pluralStringResource(R.plurals.search_results, hits.size, hits.size),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    group("search_results") {
        for (e in hits) row { shapes ->
            NavRow(
                shapes = shapes,
                title = e.title,
                summary = resultSummary(e),
                onClick = { onOpen(e) },
                leading = { RowIcon(Icons.Rounded.Search) },
            )
        }
    }
}

/** "Alarms › Alert levels" for a setting, "Alarms" for a section header, "Settings page" for a page. */
@Composable
private fun resultSummary(e: SearchEntry): String = when {
    e.isPage && e.breadcrumb.size <= 1 -> stringResource(R.string.search_page_summary)
    else -> e.breadcrumb.joinToString(" › ").ifEmpty { stringResource(R.string.search_page_summary) }
}
