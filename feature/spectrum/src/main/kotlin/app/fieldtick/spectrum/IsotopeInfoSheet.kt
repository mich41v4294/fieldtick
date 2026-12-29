package app.fieldtick.spectrum

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.fieldtick.designsystem.FtContentRow
import app.fieldtick.designsystem.FtModalSheet
import app.fieldtick.designsystem.FtRowGroup
import app.fieldtick.designsystem.FtSection
import app.fieldtick.designsystem.FtSpacing
import app.fieldtick.designsystem.FtSupportingText
import app.fieldtick.designsystem.FtTag
import app.fieldtick.designsystem.FtTone
import app.fieldtick.model.DoseFormat
import app.fieldtick.model.UnitFormat
import app.fieldtick.signal.spectrum.ChainId
import app.fieldtick.signal.spectrum.DecayMode
import app.fieldtick.signal.spectrum.EquilibriumNote
import app.fieldtick.signal.spectrum.NuclideCatalog
import app.fieldtick.signal.spectrum.NuclideFacts
import app.fieldtick.signal.spectrum.SourceKind
import java.util.Locale

/** The info sheet opened by tapping an identified line in the spectrum (or a line row in the analysis card). */
@OptIn(ExperimentalMaterial3Api::class) // FtModalSheet exposes SheetState until the non-experimental overload lands
@Composable
internal fun IsotopeInfoSheet(facts: NuclideFacts, onDismiss: () -> Unit) {
    FtModalSheet(onDismissRequest = onDismiss, title = facts.id) { IsotopeInfoContent(facts) }
}

/** The sheet body: key facts, main gamma lines, decay chain with the nuclide marked, typical sources, notes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IsotopeInfoContent(facts: NuclideFacts, modifier: Modifier = Modifier) {
    val locale = uiLocale()
    val step = NuclideCatalog.step(facts)
    val chain = NuclideCatalog.chains.getValue(facts.chain)
    val modes = step.modes.map { stringResource(modeRes(it)) }.joinToString(" \u00B7 ")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(FtSpacing.s)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(FtSpacing.s),
            verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(elementRes(facts.symbol)), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FtTag(stringResource(chainRes(facts.chain)), tone = FtTone.Neutral)
        }
        FtRowGroup(header = stringResource(R.string.sp_iso_sec_facts)) {
            row { shapes ->
                FtContentRow(shapes = shapes, trailing = { Value(UnitFormat.halfLife(step.halfLifeS, locale)) }, title = { Text(stringResource(R.string.sp_iso_half_life)) })
            }
            row { shapes ->
                FtContentRow(shapes = shapes, trailing = { Value(modes) }, title = { Text(stringResource(R.string.sp_iso_decay)) })
            }
        }
        val lines = NuclideCatalog.gammaLines(facts)
        if (lines.isNotEmpty()) {
            FtRowGroup(header = stringResource(R.string.sp_iso_sec_lines), supporting = stringResource(R.string.sp_iso_lines_note)) {
                for (l in lines) row { shapes ->
                    FtContentRow(
                        shapes = shapes,
                        trailing = { Value(percent(l.intensity, locale)) },
                        title = { Text(stringResource(R.string.sp_iso_line_value, DoseFormat.significant(l.energyKeV, locale))) },
                    )
                }
            }
        }
        FtSection(header = stringResource(R.string.sp_iso_sec_chain)) {
            Text(stringResource(chainDescRes(facts.chain)), style = MaterialTheme.typography.bodyMedium)
            val names = chain.steps.map { it.nuclide } + chain.stableEnd.joinToString(" / ")
            val cd = stringResource(R.string.sp_iso_chain_cd, names.joinToString(stringResource(R.string.sp_iso_chain_cd_sep)))
            FlowRow(
                modifier = Modifier.semantics { contentDescription = cd },
                horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(FtSpacing.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                for ((i, s) in chain.steps.withIndex()) {
                    val label = s.branchPercent?.let { stringResource(R.string.sp_iso_chain_branch, s.nuclide, percent(it / 100.0, locale)) } ?: s.nuclide
                    // The nuclide being looked at is filled, the rest outlined.
                    // The arrow belongs to the chip after it, so a line break never leaves one dangling.
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                        if (i > 0) Arrow()
                        if (s.nuclide == facts.id) FtTag(label, containerColor = MaterialTheme.colorScheme.primaryContainer, outlined = false)
                        else FtTag(label)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FtSpacing.xs)) {
                    Arrow()
                    FtTag(chain.stableEnd.joinToString(" / "), outlined = false)
                }
            }
            if (chain.steps.size > 1) {
                val index = chain.steps.indexOfFirst { it.nuclide == facts.id } + 1
                Text(stringResource(R.string.sp_iso_position, index, chain.steps.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(stringResource(R.string.sp_iso_standalone), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                stringResource(R.string.sp_iso_stable_end, chain.stableEnd.joinToString(" / ")) +
                    if (chain.truncated) " " + stringResource(R.string.sp_iso_chain_continues) else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FtSection(header = stringResource(R.string.sp_iso_sec_sources)) {
            for (s in facts.sources) Text(stringResource(sourceRes(s)), style = MaterialTheme.typography.bodyMedium)
        }
        facts.equilibrium?.let { note ->
            FtSection(header = stringResource(R.string.sp_iso_sec_notes)) {
                Text(stringResource(equilibriumRes(note)), style = MaterialTheme.typography.bodyMedium)
            }
        }
        FtSupportingText(stringResource(R.string.sp_iso_disclaimer))
    }
}

@Composable
private fun Value(text: String) = Text(text, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurface)

@Composable
private fun Arrow() = Text("\u2192", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Photons per decay as a percentage: "45.5 %", "0.847 %", "99.8 %" (three significant digits, no-break space). */
internal fun percent(fraction: Double, locale: Locale): String = DoseFormat.significant(fraction * 100.0, locale) + UnitFormat.NBSP + "%"

@StringRes
internal fun elementRes(symbol: String): Int = when (symbol) {
    "Pb" -> R.string.sp_iso_el_pb
    "Bi" -> R.string.sp_iso_el_bi
    "Ra" -> R.string.sp_iso_el_ra
    "Th" -> R.string.sp_iso_el_th
    "Pa" -> R.string.sp_iso_el_pa
    "U" -> R.string.sp_iso_el_u
    "Tl" -> R.string.sp_iso_el_tl
    "Ac" -> R.string.sp_iso_el_ac
    "K" -> R.string.sp_iso_el_k
    "Cs" -> R.string.sp_iso_el_cs
    "Co" -> R.string.sp_iso_el_co
    "Am" -> R.string.sp_iso_el_am
    "I" -> R.string.sp_iso_el_i
    "Be" -> R.string.sp_iso_el_be
    else -> error("No element name for $symbol")
}

@StringRes
internal fun chainRes(c: ChainId): Int = when (c) {
    ChainId.U238 -> R.string.sp_iso_chain_u238
    ChainId.TH232 -> R.string.sp_iso_chain_th232
    ChainId.U235 -> R.string.sp_iso_chain_u235
    ChainId.K40 -> R.string.sp_iso_chain_k40
    ChainId.CS137 -> R.string.sp_iso_chain_cs137
    ChainId.CS134 -> R.string.sp_iso_chain_cs134
    ChainId.CO60 -> R.string.sp_iso_chain_co60
    ChainId.AM241 -> R.string.sp_iso_chain_am241
    ChainId.I131 -> R.string.sp_iso_chain_i131
    ChainId.BE7 -> R.string.sp_iso_chain_be7
}

@StringRes
internal fun chainDescRes(c: ChainId): Int = when (c) {
    ChainId.U238 -> R.string.sp_iso_chain_desc_u238
    ChainId.TH232 -> R.string.sp_iso_chain_desc_th232
    ChainId.U235 -> R.string.sp_iso_chain_desc_u235
    ChainId.K40 -> R.string.sp_iso_chain_desc_k40
    ChainId.CS137 -> R.string.sp_iso_chain_desc_cs137
    ChainId.CS134 -> R.string.sp_iso_chain_desc_cs134
    ChainId.CO60 -> R.string.sp_iso_chain_desc_co60
    ChainId.AM241 -> R.string.sp_iso_chain_desc_am241
    ChainId.I131 -> R.string.sp_iso_chain_desc_i131
    ChainId.BE7 -> R.string.sp_iso_chain_desc_be7
}

@StringRes
internal fun modeRes(m: DecayMode): Int = when (m) {
    DecayMode.ALPHA -> R.string.sp_iso_mode_alpha
    DecayMode.BETA_MINUS -> R.string.sp_iso_mode_beta
    DecayMode.ELECTRON_CAPTURE -> R.string.sp_iso_mode_ec
    DecayMode.ISOMERIC_TRANSITION -> R.string.sp_iso_mode_it
}

@StringRes
internal fun sourceRes(s: SourceKind): Int = when (s) {
    SourceKind.RADON_PROGENY -> R.string.sp_iso_src_radon_progeny
    SourceKind.THORON_PROGENY -> R.string.sp_iso_src_thoron_progeny
    SourceKind.URANIUM_ORE -> R.string.sp_iso_src_uranium_ore
    SourceKind.THORIUM_MINERALS -> R.string.sp_iso_src_thorium_minerals
    SourceKind.THORIATED_PRODUCTS -> R.string.sp_iso_src_thoriated_products
    SourceKind.LEGACY_RADIUM -> R.string.sp_iso_src_legacy_radium
    SourceKind.POTASSIUM -> R.string.sp_iso_src_potassium
    SourceKind.FALLOUT -> R.string.sp_iso_src_fallout
    SourceKind.REACTOR_RELEASE -> R.string.sp_iso_src_reactor_release
    SourceKind.INDUSTRIAL_SOURCE -> R.string.sp_iso_src_industrial_source
    SourceKind.SMOKE_DETECTOR -> R.string.sp_iso_src_smoke_detector
    SourceKind.CHECK_SOURCE -> R.string.sp_iso_src_check_source
    SourceKind.NUCLEAR_MEDICINE -> R.string.sp_iso_src_nuclear_medicine
    SourceKind.COSMIC_RAYS -> R.string.sp_iso_src_cosmic_rays
}

@StringRes
internal fun equilibriumRes(n: EquilibriumNote): Int = when (n) {
    EquilibriumNote.RADIUM_PROGENY -> R.string.sp_iso_eq_radium_progeny
    EquilibriumNote.THORIUM_PROGENY -> R.string.sp_iso_eq_thorium_progeny
    EquilibriumNote.URANIUM_EARLY -> R.string.sp_iso_eq_uranium_early
    EquilibriumNote.URANIUM_235_OVERLAP -> R.string.sp_iso_eq_uranium_235_overlap
    EquilibriumNote.CESIUM_BARIUM -> R.string.sp_iso_eq_cesium_barium
    EquilibriumNote.SHORT_LIVED -> R.string.sp_iso_eq_short_lived
}
