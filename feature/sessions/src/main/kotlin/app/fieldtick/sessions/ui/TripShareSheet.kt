package app.fieldtick.sessions.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.fieldtick.designsystem.FtFilterChip
import app.fieldtick.designsystem.FtPrimaryButton
import app.fieldtick.designsystem.FtSecondaryButton
import app.fieldtick.designsystem.FtSwitch
import app.fieldtick.designsystem.FtTextField
import app.fieldtick.sessions.R
import app.fieldtick.sessions.model.ExportTarget
import app.fieldtick.sessions.model.GroupShareLines
import app.fieldtick.sessions.model.TripShareOptions
import app.fieldtick.sessions.model.TrimWalkSource
import app.fieldtick.export.TrimSpec

/**
 * "Share trip…": one `.fieldtick` file with the selected walks, their finds and optionally photos and spectra,
 * for friends who use FieldTick. Positions are exact by default (friends need the real spots); "About 100 m"
 * is for wider sharing. Nothing is uploaded: the file goes wherever the user sends it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TripShareSheet(
    sessionCount: Int,
    defaultTitle: String,
    initialAuthor: String,
    onConfirm: (TripShareOptions) -> Unit,
    onDismiss: () -> Unit,
    /** People in the group outing these walks belong to (0 = none: the "group's tracks" option is hidden). */
    groupPeople: Int = 0,
    /** Who of the group goes into a file with rounded positions (a public destination), when known (one outing). */
    groupPublicLines: GroupShareLines? = null,
    /** Settings > Sharing > coordinate blur: the position choice the sheet starts on (0 = exact). */
    defaultBlurMeters: Int = 0,
    /** Settings > Sharing > "Hide the start and end of shared tracks": the trim choice the sheet starts on. */
    trimDefault: TrimSpec = TrimSpec.OFF,
    /** Loads the walks for the trim slider and map; null = no control, the file follows [trimDefault]. */
    trimWalks: TrimWalkSource? = null,
    /** The app's map preview for the trim control (null = a plain sketch). */
    trimMap: TrimMapSlot? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        TripShareContent(
            sessionCount, defaultTitle, initialAuthor, onConfirm, Modifier.navigationBarsPadding().imePadding(), groupPeople, groupPublicLines,
            defaultBlurMeters, trimDefault, trimWalks, trimMap,
        )
    }
}

@Composable
fun TripShareContent(
    sessionCount: Int,
    defaultTitle: String,
    initialAuthor: String,
    onConfirm: (TripShareOptions) -> Unit,
    modifier: Modifier = Modifier,
    groupPeople: Int = 0,
    groupPublicLines: GroupShareLines? = null,
    defaultBlurMeters: Int = 0,
    trimDefault: TrimSpec = TrimSpec.OFF,
    trimWalks: TrimWalkSource? = null,
    trimMap: TrimMapSlot? = null,
) {
    var title by rememberSaveable { mutableStateOf(defaultTitle) }
    val trimState = rememberShareTrimState(trimDefault, trimWalks)
    val trimBlocked = trimState.blocked
    var group by rememberSaveable { mutableStateOf(true) }
    var author by rememberSaveable { mutableStateOf(initialAuthor) }
    var photos by rememberSaveable { mutableStateOf(false) }
    // Spectra and saved areas: on for friends (exact positions), off once positions are rounded for wider sharing, until the user decides.
    var spectra by rememberSaveable { mutableStateOf(defaultBlurMeters <= 0) }
    var spectraChosen by rememberSaveable { mutableStateOf(false) }
    var voice by rememberSaveable { mutableStateOf(false) }
    var privateFinds by rememberSaveable { mutableStateOf(false) }
    var blur by rememberSaveable { mutableStateOf(TripShareOptions.nearestBlur(defaultBlurMeters)) }
    val rounded = blur > 0
    var areas by rememberSaveable { mutableStateOf(defaultBlurMeters <= 0) }
    var areasChosen by rememberSaveable { mutableStateOf(false) }
    fun setBlur(value: Int) {
        blur = value
        if (!areasChosen) areas = value <= 0
        if (!spectraChosen) spectra = value <= 0
    }
    fun options(target: ExportTarget) = TripShareOptions(
        title = title.trim().ifEmpty { defaultTitle },
        author = author.trim(),
        includePhotos = photos,
        includeSpectra = spectra,
        includeVoiceNotes = voice && !rounded,
        roundMeters = blur,
        includeGroup = group && groupPeople > 0,
        includeAreas = areas,
        includePrivateFinds = privateFinds,
        target = target,
        customTitle = title.trim().let { it.isNotEmpty() && it != defaultTitle.trim() },
        trim = trimState.choice,
    )
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
    // Save / Share stay pinned below the scrolling options.
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.st_trip_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            pluralStringResource(R.plurals.st_trip_intro, sessionCount, sessionCount),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FtTextField(
            title, { title = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.st_trip_name)) },
        )
        FtTextField(
            author, { author = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.st_trip_author)) },
            supportingText = { Text(stringResource(R.string.st_trip_author_hint)) },
        )
        if (groupPeople > 0) {
            // Rounded positions are for wider sharing: friends' data follows their consent there (GroupShare.tripForDestination).
            SwitchRow(stringResource(R.string.st_trip_group), stringResource(if (rounded) R.string.st_trip_group_rounded_hint else R.string.st_trip_group_hint), group) { group = it }
            if (rounded && group) groupPublicLines?.let { GroupShareLinesText(it, Modifier.fillMaxWidth()) }
        }
        SwitchRow(
            stringResource(R.string.st_trip_private_finds),
            stringResource(if (rounded) R.string.st_trip_private_finds_rounded_hint else R.string.st_trip_private_finds_hint),
            privateFinds,
        ) { privateFinds = it }
        SwitchRow(stringResource(R.string.st_trip_photos), stringResource(R.string.st_trip_photos_hint), photos) { photos = it }
        SwitchRow(stringResource(R.string.st_trip_spectra), null, spectra) { spectra = it; spectraChosen = true }
        SwitchRow(stringResource(R.string.st_trip_areas), stringResource(R.string.st_trip_areas_hint), areas) { areas = it; areasChosen = true }
        SwitchRow(
            stringResource(R.string.st_trip_voice),
            stringResource(if (rounded) R.string.st_trip_voice_rounded_hint else R.string.st_trip_voice_hint),
            voice && !rounded,
            enabled = !rounded,
        ) { voice = it }
        Text(stringResource(R.string.st_trip_positions), style = MaterialTheme.typography.titleSmall)
        // The same levels as Settings > Sharing; the sheet starts on the Settings value.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (m in TripShareOptions.BLUR_CHOICES) {
                FtFilterChip(selected = blur == m, onClick = { setBlur(m) }, label = { Text(blurLabel(m), maxLines = 1) })
            }
        }
        Text(
            if (rounded) stringResource(R.string.st_trip_pos_rounded_hint, gridLabel(blur)) else stringResource(R.string.st_trip_pos_exact_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (trimWalks != null) TrimStartEndSection(trimState, trimMap)
        Text(
            stringResource(R.string.st_trip_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            FtSecondaryButton(onClick = { onConfirm(options(ExportTarget.SAVE)) }, enabled = !trimBlocked, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.Download, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.st_export_save), maxLines = 1)
            }
            FtPrimaryButton(onClick = { onConfirm(options(ExportTarget.SHARE)) }, enabled = !trimBlocked, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.st_export_share), maxLines = 1)
            }
        }
    }
}

@Composable
private fun gridLabel(meters: Int): String =
    if (meters >= 1000 && meters % 1000 == 0) stringResource(R.string.st_trip_grid_km, meters / 1000) else stringResource(R.string.st_trip_grid_m, meters)

@Composable
private fun SwitchRow(label: String, hint: String?, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.size(12.dp))
        FtSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
