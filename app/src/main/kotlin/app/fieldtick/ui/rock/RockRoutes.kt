package app.fieldtick.ui.rock

import app.fieldtick.detector.Capability
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.fieldtick.FieldTickApp
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.live.rock.RockHelpScreen
import app.fieldtick.live.rock.RockWizardScreen
import app.fieldtick.live.systemReducedMotion
import app.fieldtick.ui.live.GraphLiveRecords

/** The guided standard rock measurement (FieldTick Rock Protocol). */
@Composable
fun RockWizardRoute(
    onClose: () -> Unit,
    onOpenHelp: () -> Unit,
    onOpenFind: (Long) -> Unit,
    findId: Long? = null,
) {
    val app = LocalContext.current.app
    val res = LocalResources.current
    val vm: RockWizardViewModel = viewModel(
        key = (if (findId == null) "rock-wizard" else "rock-wizard-$findId") + "-" + LocalConfiguration.current.locales.toLanguageTags(),
        factory = factory(app, findId) { rank, total -> res.getString(R.string.ft_rock_standard_rank, rank, total) },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val close by rememberUpdatedState(onClose)
    val help by rememberUpdatedState(onOpenHelp)
    val find by rememberUpdatedState(onOpenFind)
    LaunchedEffect(vm) {
        vm.effects.collect { e ->
            when (e) {
                RockWizardEffect.Close -> close()
                RockWizardEffect.OpenHelp -> help()
                is RockWizardEffect.OpenFind -> find(e.findId)
            }
        }
    }
    androidx.activity.compose.BackHandler { vm.onBack() }
    RockWizardScreen(state, vm)
}

/** "How to measure a rock". [onStart] null hides the start button (opened from the wizard itself). */
@Composable
fun RockHelpRoute(onBack: () -> Unit, onStart: (() -> Unit)?) {
    RockHelpScreen(onBack = onBack, onStart = onStart)
}

private fun factory(app: FieldTickApp, findId: Long?, rankText: (Int, Int) -> String) = viewModelFactory {
    initializer {
        val g = app.graph
        val live = GraphLiveRecords(app)
        RockWizardViewModel(
            survey = g.state,
            commands = g.commands,
            settings = g.settings,
            records = object : RockWizardRecords {
                override suspend fun standardRank(rockId: Long, geometry: String) = g.dataAsync().rocks.rank(rockId, onlyCompliant = true, geometry = geometry)
                override suspend fun discardRock(rockId: Long?, findId: Long?, spectrumId: Long?, startedAtWallMs: Long) =
                    live.discardRock(rockId, findId, spectrumId, startedAtWallMs)
                override suspend fun nameFind(findId: Long, name: String) {
                    val finds = g.dataAsync().finds
                    finds.get(findId)?.let { finds.rename(findId, name, it.note) }
                }
            },
            rankText = rankText,
            reduceMotion = systemReducedMotion(app),
            // Spectrum steps only for detectors with a spectrometer: the connected one's capabilities, else the last
            // detector's (remembered), else assume yes.
            supportsSpectrum = { s ->
                val caps = s.device?.capabilities ?: g.knownDetectors.last.value?.capabilities
                caps?.let { Capability.SPECTRUM in it } ?: true
            },
            detectorName = { s -> s.device?.let(g::detectorName) ?: g.knownDetectors.last.value?.name },
            findId = findId,
        )
    }
}
