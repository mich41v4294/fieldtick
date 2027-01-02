@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)

package app.fieldtick.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.fieldtick.model.AlarmLevel
import app.fieldtick.model.LevelPalette

// The remaining gallery pages (2 buttons, 3 labels and misc, 4 tokens). Strings are English: the gallery is a dev tool.

@Composable
private fun Wrap(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
        verticalArrangement = Arrangement.spacedBy(FtSpacing.s),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** FtTimeline: the full form (a sheet row) and the compact floating pill, with a close control. */
@Composable
internal fun GalleryTimeline() {
    val stops = listOf(
        FtTimelineStop("1876\u20131880", "Military survey"),
        FtTimelineStop("1953", "Orthophoto"),
        FtTimelineStop("1988", "Orthophoto"),
        FtTimelineStop("2003", "Orthophoto"),
        FtTimelineStop("2015", "Orthophoto"),
    )
    var selected by remember { mutableIntStateOf(1) }
    FtSection(header = "Timeline", supporting = "Discrete stops: tap a chip, drag the scrubber, or adjust with TalkBack. The compact form floats over the map.") {
        FtTimeline(stops, selected, { selected = it }, title = "Imagery year")
        FtTimeline(
            stops, selected, { selected = it }, compact = true, title = "Imagery year",
            trailing = { FtIconButton(Icons.Rounded.Close, "Close", onClick = {}) },
        )
    }
}

/** FtThumbTile / FtThumbTileGrid (exclusive picture choice) and FtStyleCard (preset cards). */
@Composable
internal fun GalleryMapStyles() {
    var tile by remember { mutableIntStateOf(0) }
    val names = listOf("Topo", "Standard", "Satellite", "Tourist", "Historic")
    val colors = listOf(Color(0xFFCFE0C0), Color(0xFFF2EFE9), Color(0xFF3B4A2C), Color(0xFFEDE6CE), Color(0xFFC9BFA5))
    FtSection(header = "Picture choice", supporting = "One tile per option, a check on the chosen one; two per row from font scale 1.3, one per row from 1.8.") {
        FtThumbTileGrid(names.size) { i, m, wide ->
            FtThumbTile(names[i], tile == i, "Selected", { tile = i }, m, wide) { pm -> Box(pm.background(colors[i])) }
        }
    }
    FtSection(header = "Style cards", supporting = "Presets with their layers; the chosen card can show how far the map has moved from it.") {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            FtStyleCard("Field", "Topo · 3 layers", Icons.Rounded.Explore, listOf(Icons.Rounded.Route, Icons.Rounded.Place), false, "Selected", {}, Modifier.weight(1f).fillMaxHeight())
            FtStyleCard(
                "Prospecting", "Topo · 7 layers", Icons.Rounded.Search,
                List(7) { listOf(Icons.Rounded.Route, Icons.Rounded.Place, Icons.Rounded.Terrain)[it % 3] }, true, "Selected", {}, Modifier.weight(1f).fillMaxHeight(), badge = "+3 changes",
            )
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            FtStyleCard("Save current", "As your own style", Icons.Rounded.Add, emptyList(), false, "Selected", {}, Modifier.weight(1f).fillMaxHeight(), action = true)
        }
    }
}

@Composable
internal fun GalleryButtons() {
    val scheme = MaterialTheme.colorScheme
    FtSection(header = "Pill buttons", supporting = "Every button keeps a 48 dp target (56 dp in glove mode).") {
        Wrap {
            FtTonalButton(onClick = {}) { Text("Tonal") }
            FtTonalButton(onClick = {}, enabled = false) { Text("Tonal disabled") }
            FtDestructiveButton(onClick = {}) { Icon(Icons.Rounded.Delete, null, Modifier.size(FtSize.iconSmall)); Text("  Leave group") }
            FtDestructiveButton(onClick = {}, enabled = false) { Text("Destructive disabled") }
        }
    }
    FtSection(header = "Dialog buttons") {
        Wrap {
            FtDialogDismissButton(onClick = {}) { Text("Cancel") }
            FtDialogConfirmButton(onClick = {}) { Text("Save") }
            FtDialogConfirmButton(onClick = {}, destructive = true) { Text("Delete") }
            FtDialogConfirmButton(onClick = {}, enabled = false) { Text("Disabled") }
            FtDialogDismissButton(onClick = {}, enabled = false) { Text("Disabled") }
        }
    }
    FtSection(header = "Button row (all kinds, overflow at large font)") {
        FtButtonRow(
            listOf(
                FtAction("Filled", {}, FtButtonKind.Filled, Icons.Rounded.Download),
                FtAction("Tonal", {}, FtButtonKind.Tonal),
                FtAction("Outlined", {}, FtButtonKind.Outlined),
                FtAction("Text", {}, FtButtonKind.Text),
                FtAction("Disabled", {}, FtButtonKind.Filled, enabled = false),
            ),
        )
    }
    FtSection(header = "Connected toggle buttons") {
        var selected by remember { mutableIntStateOf(1) }
        val labels = listOf("1\u00A0min", "5\u00A0min", "1\u00A0h", "All")
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupGap)) {
            labels.forEachIndexed { i, label ->
                ToggleButton(
                    checked = selected == i,
                    onCheckedChange = { selected = i },
                    shapes = connectedToggleButtonShapes(i, labels.size, selected),
                ) { Text(label) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(ButtonGroupGap)) {
            ToggleButton(checked = true, onCheckedChange = {}, shapes = connectedToggleButtonShapes(0, 1, 0)) { Text("Single") }
        }
    }
    FtSection(header = "On a coloured container", supporting = "Border and label contrast are checked against the container (FtButtonDefaults, border ratio at least ${FtButtonDefaults.MIN_BORDER_RATIO}).") {
        listOf(
            Triple("Primary container", scheme.primaryContainer, scheme.onPrimaryContainer),
            Triple("Error container", scheme.errorContainer, scheme.onErrorContainer),
            Triple("Tertiary container", scheme.tertiaryContainer, scheme.onTertiaryContainer),
        ).forEach { (name, container, onContainer) ->
            Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(container)) {
                Column(Modifier.fillMaxWidth().paddingAll(), verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                    Text(name, color = onContainer, style = MaterialTheme.typography.titleSmall)
                    Wrap {
                        FtOnContainerButton(onClick = {}, container = container, onContainer = onContainer) { Text("Primary") }
                        FtOnContainerOutlinedButton(onClick = {}, container = container, onContainer = onContainer) { Text("Secondary") }
                        FtOnContainerOutlinedButton(onClick = {}, container = container, onContainer = onContainer, destructive = true) { Text("Destructive") }
                        FtOnContainerButton(onClick = {}, container = container, onContainer = onContainer, enabled = false) { Text("Off") }
                        FtOnContainerOutlinedButton(onClick = {}, container = container, onContainer = onContainer, enabled = false) { Text("Off") }
                    }
                }
            }
        }
    }
}

private val ButtonGroupGap = 2.dp

private fun Modifier.paddingAll(): Modifier = padding(FtSpacing.m)

@Composable
internal fun GalleryLabelsAndMisc() {
    FtSection(header = "Tags and badges", supporting = "Read-only labels: no ripple, no button role.") {
        Wrap {
            FtTag("Outlined")
            FtTag("No border", outlined = false)
            FtTag("Filled", containerColor = MaterialTheme.colorScheme.secondaryContainer, outlined = false)
            FtTag("BLE", shape = CircleShape, containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, outlined = false)
            FtTag("SPP", compact = true, shape = CircleShape, containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, outlined = false)
            FtTag("Background", icon = Icons.Rounded.Landscape, containerColor = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer, outlined = false)
            FtTag("Ok", tone = FtTone.Ok)
            FtTag("Warn", tone = FtTone.Warn)
            FtTag("Error", tone = FtTone.Error)
            StaticChip("StaticChip (legacy name)")
            ExperimentalBadge("Experimental", "Experimental support, not yet verified on real hardware")
            ExperimentalBadge("Request support", "Not working? Request support", onClick = {})
        }
        FtTag("A very long tag text that has to wrap or ellipsise politely on a narrow screen with large fonts")
    }
    FtSection(header = "Horizontal edge fade", supporting = "ftHorizontalEdgeFade keeps the clipped edge of a scrolling row visible as a scroll hint.") {
        val scroll = rememberScrollState()
        Row(
            Modifier.fillMaxWidth().ftHorizontalEdgeFade(scroll).horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
        ) {
            repeat(8) { FtTag("Scrollable tag $it") }
        }
    }
    FtSection(header = "Notification badge", supporting = "FtBadge marks an anchor (a nav icon, a row) with a dot or a short count; pair it with Material's BadgedBox so it overlaps the anchor.") {
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.l), verticalAlignment = Alignment.CenterVertically) {
            BadgedBox(badge = { FtBadge() }) { Icon(Icons.Rounded.Download, contentDescription = "Downloads with a badge") }
            BadgedBox(badge = { FtBadge(containerColor = MaterialTheme.colorScheme.error) }) { Icon(Icons.Rounded.Delete, contentDescription = "Trash with an error badge") }
            BadgedBox(badge = { FtBadge { Text("12") } }) { Icon(Icons.Rounded.Groups, contentDescription = "Group invites with a count") }
        }
    }
    FtSection(header = "Status chips (long text, two lines)") {
        FtStatusChip("Detector battery is low, charge it soon", FtTone.Warn)
        FtStatusChip("One line only", FtTone.Ok, maxLines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalAlignment = Alignment.CenterVertically) {
            FtStatusGlyph(Icons.Rounded.Download, "Downloaded 3 packs", text = "3")
            FtStatusGlyph(Icons.Rounded.Groups, "Members: 4", text = "4", tint = MaterialTheme.colorScheme.primary)
            FtStatusGlyph(Icons.Rounded.Delete, "Trashed", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    FtSection(header = "Metric tiles (all tones)", supporting = "FtValueTile: value first, for four-across grids; tones and an explain corner are optional.") {
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            FtMetricTile("Neutral", "1", Modifier.weight(1f))
            FtMetricTile("Ok", "2", Modifier.weight(1f), tone = FtTone.Ok)
            FtMetricTile("Warn", "3", Modifier.weight(1f), tone = FtTone.Warn)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            FtMetricTile("Error", "4", Modifier.weight(1f), tone = FtTone.Error)
            FtMetricTile("Offline", "5", Modifier.weight(1f), tone = FtTone.Offline)
            FtMetricTile("Syncing", "6", Modifier.weight(1f), tone = FtTone.Syncing)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
            FtValueTile("12 345", "Counts per second", Modifier.weight(1f))
            FtValueTile("2.4", "×\u00A0bg", Modifier.weight(1f), tones = ftToneColors(FtTone.Warn), onInfo = {})
            FtValueTile("1.5x", "Exaggeration", Modifier.weight(1f), labelLines = 1)
        }
    }
    FtSection(header = "Section text") {
        FtSectionHeader("Section header")
        FtSectionHeader("Section header with a trailing action", trailing = { FtTonalButton(onClick = {}) { Text("Show all") } })
        FtSupportingText("Supporting text sits under a section and explains it in one or two sentences.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("What is σ?")
            FtInfoButton("σ", "The standard deviation of the measured rate.")
        }
    }
    FtRowGroup(header = "Content rows") {
        row { FtContentRow(shapes = it, title = { Text("Static content, no click") }, supporting = { Text("Supporting line") }) }
        row { FtContentRow(shapes = it, leading = { FtRowIcon(Icons.Rounded.Download) }, trailing = { FtStatusChip("Ok", FtTone.Ok) }, title = { Text("With icon and trailing chip") }) }
    }
    FtSection(header = "Action row", supporting = "FtActionRow: badge, text and action buttons; from a font scale of 1.5 the buttons move below the text.") {
        FtActionRow(
            leading = { FtShapeIcon(Icons.Rounded.Download, MaterialTheme.shapes.medium, MaterialTheme.colorScheme.secondaryContainer) },
            supporting = { Text("Every sample with time, position, μSv/h and cps") },
            actions = {
                FtIconButton(Icons.Rounded.Download, "Save CSV spreadsheet", onClick = {})
                FtIconButton(Icons.Rounded.Share, "Share CSV spreadsheet", onClick = {})
            },
        ) { Text("CSV spreadsheet") }
    }
    FtSection(header = "Loading box") {
        FtLoadingBox(Modifier.height(120.dp), message = "Loading records")
        FtLoadingBox(Modifier.height(96.dp))
    }
    FtSection(header = "Snackbar (hosted, stacked action, content-style)") {
        val host = remember { SnackbarHostState() }
        LaunchedEffect(Unit) {
            host.showSnackbar(object : SnackbarVisuals {
                override val message = "Export finished"
                override val actionLabel: String? = "Open"
                override val withDismissAction = false
                override val duration = SnackbarDuration.Indefinite
            })
        }
        FtSnackbarHost(host, snackbar = { FtSnackbar(it) })
        Text("snackbarActionOnNewLine = ${snackbarActionOnNewLine()}", style = MaterialTheme.typography.labelSmall)
        FtSnackbar(action = { FtTonalButton(onClick = {}) { Text("Open") } }) { Text("Content-style bar composed without a host") }
    }
    FtSection(header = "Navigation pieces") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FtBackButton(onClick = {})
            Text("FtBackButton; scaffold bar sizes: ${FtBarSize.values().joinToString()}; behaviours: ${FtBarBehavior.values().joinToString()}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        }
    }
    FtSection(header = "Font-scale cap (max 1.0 inside)") {
        FtCapFontScale(1.0f) { Text("Capped label stays at normal size", style = MaterialTheme.typography.titleMedium) }
        Text("Uncapped text follows the system size", style = MaterialTheme.typography.titleMedium)
    }
    FtSection(header = "Hero value, cps note, empty states") {
        FtHeroValue("123", unit = "cps", description = "123 counts per second")
        Text(ftCpsCompareNote(), style = MaterialTheme.typography.bodySmall)
        FtEmptyState("Nothing here yet", message = "No action needed.")
        FtEmptyState("Two ways to start", message = "The action slot takes any content.", action = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
                FtPrimaryButton(onClick = {}) { Text("Start measurement") }
                FtTonalButton(onClick = {}) { Text("How it works") }
            }
        })
    }
    FtSection(header = "Topo backdrop (invented terrain)", contentPadding = PaddingValues(0.dp)) {
        val colors = topoColorsFrom(MaterialTheme.colorScheme)
        Canvas(Modifier.fillMaxWidth().height(140.dp)) { drawTopoBackdrop(colors) }
    }
}

@Composable
internal fun GalleryTokens() {
    FtSection(header = "FtSpacing") {
        listOf("xxs" to FtSpacing.xxs, "xs" to FtSpacing.xs, "s" to FtSpacing.s, "m" to FtSpacing.m, "l" to FtSpacing.l, "xl" to FtSpacing.xl, "xxl" to FtSpacing.xxl)
            .forEach { (n, v) -> Swatch(n, v.value.toInt().toString() + " dp", Modifier.width(v).height(FtSpacing.l), MaterialTheme.colorScheme.primary) }
    }
    FtSection(header = "FtSize") {
        listOf(
            "icon" to FtSize.icon, "iconLarge" to FtSize.iconLarge, "iconSmall" to FtSize.iconSmall, "iconXs" to FtSize.iconXs,
            "touch" to FtSize.touch, "touchGlove" to FtSize.touchGlove, "compactButton" to FtSize.compactButton, "avatar" to FtSize.avatar,
            "chip" to FtSize.chip, "illustration" to FtSize.illustration, "loading" to FtSize.loading, "loadingContained" to FtSize.loadingContained,
        ).forEach { (n, v) -> Swatch(n, v.value.toInt().toString() + " dp", Modifier.size(v), MaterialTheme.colorScheme.secondary) }
    }
    FtSection(header = "FtElevation") {
        Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.l), modifier = Modifier.padding(FtSpacing.s)) {
            listOf("tonal" to FtElevation.tonal, "chip" to FtElevation.chip, "raised" to FtElevation.raised, "floating" to FtElevation.floating, "sheet" to FtElevation.sheet).forEach { (n, v) ->
                androidx.compose.material3.Surface(
                    modifier = Modifier.size(FtSize.touch + FtSpacing.l), shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = v,
                ) { Box(contentAlignment = Alignment.Center) { Text("$n\n${v.value.toInt()}\u00A0dp", style = MaterialTheme.typography.labelSmall) } }
            }
        }
    }
    FtSection(header = "FtAlpha (primary at each step)") {
        listOf(
            "disabledContainer" to FtAlpha.disabledContainer, "disabled" to FtAlpha.disabled, "tintDark" to FtAlpha.tintDark,
            "tintLight" to FtAlpha.tintLight, "subtle" to FtAlpha.subtle, "medium" to FtAlpha.medium, "strong" to FtAlpha.strong,
        ).forEach { (n, a) -> Swatch(n, a.toString(), Modifier.size(FtSize.touch, FtSize.chip), MaterialTheme.colorScheme.primary.copy(alpha = a)) }
    }
    FtSection(header = "Level palette (LevelPalette: LIGHT, DARK, ON_BLACK; LevelColors / levelColor / levelInk in the UI)") {
        val surfaces = mapOf(
            LevelPalette.Variant.LIGHT to Color(0xFFFFFFFF),
            LevelPalette.Variant.DARK to Color(0xFF10140F),
            LevelPalette.Variant.ON_BLACK to Color(0xFF000000),
        )
        val labels = listOf("calm", "notice", "warning", "danger", "lost")
        LevelPalette.Variant.entries.forEach { variant ->
            Text(variant.name, style = MaterialTheme.typography.labelLarge)
            Row(
                Modifier.background(surfaces.getValue(variant)).padding(FtSpacing.s),
                horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
            ) {
                AlarmLevel.entries.forEachIndexed { i, level ->
                    val fill = Color(LevelPalette.color(level, variant))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(FtSize.touch, FtSize.chip).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
                            Text("Aa", color = Color(LevelPalette.ink(level, variant)))
                        }
                        Text(labels[i], style = MaterialTheme.typography.labelSmall, color = fill)
                    }
                }
            }
        }
    }
    FtSection(header = "FieldTickPalettes (static brand schemes: dynamic colour off, previews, screenshot tests)") {
        listOf("light" to FieldTickPalettes.light, "dark" to FieldTickPalettes.dark).forEach { (name, scheme) ->
            Text(name, style = MaterialTheme.typography.labelLarge)
            Wrap {
                Swatch("primary", "", Modifier.size(FtSize.touch, FtSize.chip), scheme.primary)
                Swatch("primaryContainer", "", Modifier.size(FtSize.touch, FtSize.chip), scheme.primaryContainer)
                Swatch("secondaryContainer", "", Modifier.size(FtSize.touch, FtSize.chip), scheme.secondaryContainer)
                Swatch("tertiaryContainer", "", Modifier.size(FtSize.touch, FtSize.chip), scheme.tertiaryContainer)
                Swatch("error", "", Modifier.size(FtSize.touch, FtSize.chip), scheme.error)
                Swatch("errorContainer", "", Modifier.size(FtSize.touch, FtSize.chip), scheme.errorContainer)
                Swatch("surface", "", Modifier.size(FtSize.touch, FtSize.chip), scheme.surface)
            }
        }
    }
    FtSection(header = "TrimColors (walk-trim markers: the sessions legend and the map overlay share them)") {
        listOf(
            "START_ARGB" to TrimColors.START_ARGB,
            "END_ARGB" to TrimColors.END_ARGB,
            "CUT_ARGB" to TrimColors.CUT_ARGB,
        ).forEach { (n, argb) -> Swatch(n, "#%06X".format(argb and 0xFFFFFF), Modifier.size(FtSize.touch, FtSize.chip), Color(argb)) }
        Text("CUT_HEX = ${TrimColors.CUT_HEX}", style = MaterialTheme.typography.labelMedium)
    }
    FtSection(header = "Tone colours (container, content, accent)") {
        FtTone.values().forEach { tone ->
            val c = ftToneColors(tone)
            Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(FtSize.touch, FtSize.chip).clip(CircleShape).background(c.container), contentAlignment = Alignment.Center) { Text("Aa", color = c.content) }
                Box(Modifier.size(FtSize.chip).clip(CircleShape).background(c.accent))
                Icon(ftToneIcon(tone), contentDescription = null)
                Text(tone.name)
            }
        }
    }
    FtSection(header = "Typography and ink") {
        val t = MaterialTheme.typography
        Text("Display medium emphasized", style = t.displayMediumEmphasized)
        Text("Headline small", style = t.headlineSmall)
        Text("Title large emphasized", style = t.titleLargeEmphasized)
        Text("Title medium", style = t.titleMedium)
        Text("Body large", style = t.bodyLarge)
        Text("Body medium", style = t.bodyMedium)
        Text("Label large", style = t.labelLarge)
        Text("0123456789 ftCodeStyle", style = ftCodeStyle())
        Wrap {
            listOf(Color.White, Color.Black, LevelColors.notice, LevelColors.danger).forEach { bg ->
                Box(Modifier.background(bg).paddingAll()) { Text("ftInkOn", color = ftInkOn(bg)) }
            }
        }
    }
    FtSection(header = "Shapes and surface levels (elevation by tone)") {
        val s = MaterialTheme.shapes
        val c = MaterialTheme.colorScheme
        Wrap {
            listOf("xs" to s.extraSmall, "s" to s.small, "m" to s.medium, "l" to s.large, "xl" to s.extraLarge).forEach { (n, shape) ->
                Box(Modifier.size(FtSize.touch + 16.dp).clip(shape).background(c.surfaceContainerHigh).border(1.dp, c.outlineVariant, shape), contentAlignment = Alignment.Center) { Text(n) }
            }
        }
        Wrap {
            listOf("lowest" to c.surfaceContainerLowest, "low" to c.surfaceContainerLow, "container" to c.surfaceContainer, "high" to c.surfaceContainerHigh, "highest" to c.surfaceContainerHighest)
                .forEach { (n, col) -> Swatch(n, "", Modifier.size(FtSize.touch + 16.dp, FtSize.chip), col) }
        }
    }
}

@Composable
private fun Swatch(name: String, value: String, modifier: Modifier, color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(FtSpacing.s), verticalAlignment = Alignment.CenterVertically) {
        Box(modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant).background(color))
        Text("$name $value".trim(), style = MaterialTheme.typography.labelMedium)
    }
}
