package app.fieldtick.ui.car

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.fieldtick.R
import app.fieldtick.app
import app.fieldtick.designsystem.FtBanner
import app.fieldtick.designsystem.FtBannerAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsCar
import app.fieldtick.designsystem.FtTone

/**
 * "Looks like you are driving. Open car mode?" (docs/design/CAR_MODE.md): a question, never an action. Shown on the
 * Live screen while a detector is connected and the phone moves like a car (or is connected to a car).
 */
@Composable
fun CarSuggestionBanner(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val monitor = LocalContext.current.app.graph.carSuggestion
    val suggest by monitor.suggest.collectAsStateWithLifecycle()
    if (!suggest) return
    FtBanner(
        title = stringResource(R.string.car_suggest_title),
        message = stringResource(R.string.car_suggest_text),
        modifier = modifier,
        tone = FtTone.Neutral,
        icon = Icons.Rounded.DirectionsCar,
        actionLabel = stringResource(R.string.car_suggest_open),
        onAction = onOpen,
        secondaryActions = listOf(
            FtBannerAction(stringResource(R.string.car_suggest_later), monitor::dismiss),
            FtBannerAction(stringResource(R.string.car_suggest_never), monitor::never),
        ),
    )
}
