package app.fieldtick.ui.map.layers

import app.fieldtick.map.layers.LayerId

/** The geology overlay row: switch, opacity and the link to the source map. Null in previews that do not need it. */
internal class GeologyControls(
    val enabled: Boolean,
    val opacity: Float,
    val onEnabled: (Boolean) -> Unit,
    val onOpacityLive: (Float) -> Unit,
    val onOpacityCommit: (Float) -> Unit,
    val onOpenSource: () -> Unit,
)

/** A Czech WMS overlay row (protected areas, cadastral parcels, contour lines): only a switch. Null in previews that do not need it. */
internal class OverlaySwitchControls(val enabled: Boolean, val onEnabled: (Boolean) -> Unit)

/** What the sheet needs to flip and pin layers; shared with the quick chips so a chip and its row never disagree. */
internal class LayerControls(
    val snapshot: LayerSnapshot,
    val pinned: List<LayerId>,
    val onToggle: (LayerId, Boolean) -> Unit,
    val onPin: (LayerId, Boolean) -> Unit,
)
